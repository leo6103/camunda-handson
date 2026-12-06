package io.leo.idpconnector;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import io.camunda.connector.api.error.ConnectorException;
import io.leo.idpconnector.Model.ExtractRequest;
import io.leo.idpconnector.Model.ExtractResult;
import io.leo.idpconnector.Model.FieldDetail;
import io.leo.idpconnector.Model.FieldSpec;
import io.leo.idpconnector.Model.Metadata;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The extraction itself, independent of the connector runtime so it can be tested with a fake endpoint. */
public class ExtractService {
  static final int MAX_PROMPT_CHARS = 150_000;

  private final ObjectMapper json;
  private final OpenAiClient openai;
  private final Pricing pricing;

  public ExtractService(ObjectMapper json, OpenAiClient openai) {
    this(json, openai, Pricing.fromEnv());
  }

  public ExtractService(ObjectMapper json, OpenAiClient openai, Pricing pricing) {
    this.json = json;
    this.openai = openai;
    this.pricing = pricing;
  }

  public ExtractResult extract(ExtractRequest req, byte[] bytes, String contentType, String fileName) {
    long t0 = System.currentTimeMillis();
    boolean pdf = "application/pdf".equals(contentType);
    boolean multimodal = req.multimodal();
    if (!multimodal && !pdf)
      throw new ConnectorException("UNSUPPORTED_DOCUMENT", "The text engine reads PDFs only (got " + contentType + "); use the multimodal engine for images");

    // Pages are needed to build the text prompt and to verify quotes; a scan may have none (then quotes cannot be checked).
    List<String> pages = pdf ? PdfPages.read(bytes) : List.of();
    boolean hasText = PdfPages.hasText(pages);
    if (!multimodal && !hasText)
      throw new ConnectorException("NO_TEXT_LAYER", "The PDF has no text layer (a scan?). Use the multimodal engine");

    String user = multimodal ? Prompts.fieldList(req.fields()) + "\nThe document is attached." : Prompts.withText(req.fields(), pages, MAX_PROMPT_CHARS);
    boolean truncated = !multimodal && user.length() >= MAX_PROMPT_CHARS;
    OpenAiClient.Reply reply = openai.chat(req.endpoint(), headers(req.headers()), req.model(), Prompts.SYSTEM, user,
        multimodal ? bytes : null, contentType, fileName);

    Map<String, AnswerParser.Raw> raw = AnswerParser.parse(json, reply.content(), reply.logprobs());
    Map<String, JsonNode> values = new LinkedHashMap<>();
    Map<String, FieldDetail> details = new LinkedHashMap<>();
    for (FieldSpec f : req.fields()) {
      AnswerParser.Raw r = raw.get(f.name());
      JsonNode value = r == null || r.value() == null ? NullNode.getInstance() : r.value();
      values.put(f.name(), value);
      if (value.isNull()) {
        details.put(f.name(), new FieldDetail(value, null, null, null, r == null ? null : r.minProbability(), r == null ? null : r.averageProbability()));
        continue;
      }
      Grounding.Result g = Grounding.check(r.quote(), r.page(), pages);
      Boolean grounded = g == null ? (r.quote() == null || r.quote().isBlank() ? (hasText ? Boolean.FALSE : null) : null) : Boolean.valueOf(g.grounded());
      Integer page = g != null && g.grounded() ? g.page() : r.page();
      details.put(f.name(), new FieldDetail(value, page, r.quote(), grounded, r.minProbability(), r.averageProbability()));
    }
    return new ExtractResult(values, details,
        new Metadata(reply.totalTokens(), reply.inputTokens(), reply.outputTokens(), pricing.cost(req.model(), reply.inputTokens(), reply.outputTokens()),
            System.currentTimeMillis() - t0, req.model(), multimodal ? "multimodal" : "pdfBox", pages.size(), truncated));
  }

  private Map<String, String> headers(String headersJson) {
    try {
      return json.readValue(headersJson, new TypeReference<LinkedHashMap<String, String>>() {});
    } catch (Exception e) {
      // never echo the value: it holds the API key
      throw new ConnectorException("HEADERS_INVALID", "The headers input is not a JSON object of strings (check the secret IDP_OPENAI_COMPATIBLE_HEADERS)");
    }
  }
}
