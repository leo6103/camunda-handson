package io.leo.idpconnector;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import io.camunda.connector.api.document.Document;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;

/** Input of the connector: what the hub-generated template puts into the task's inputs. */
public final class Model {
  private Model() {}

  /**
   * @param pattern optional regex the value should match (told to the model; the hub checks it afterwards)
   * @param allowedValues optional list the value must come from (told to the model; the hub checks it afterwards)
   */
  public record FieldSpec(@NotBlank String name, String type, @NotBlank String prompt, boolean required, String pattern,
      List<String> allowedValues) {
    public FieldSpec(String name, String type, String prompt, boolean required) {
      this(name, type, prompt, required, null, null);
    }

    public String typeOrString() {
      return type == null || type.isBlank() ? "STRING" : type;
    }
  }

  public record ExtractRequest(
      @NotNull Document document,
      /** pdfBox: the model gets the text of each page. multimodal: the model gets the file itself. */
      String extractor,
      @NotBlank String model,
      /** OpenAI-compatible base URL, e.g. https://api.openai.com/v1 (from a secret). */
      @NotBlank String endpoint,
      /** JSON object of HTTP headers, e.g. {"Authorization":"Bearer ..."} (from a secret). */
      @NotBlank String headers,
      @NotEmpty List<FieldSpec> fields) {
    public boolean multimodal() {
      return "multimodal".equals(extractor);
    }
  }

  /** What the model said about one field and how far we trust it. */
  @JsonInclude(JsonInclude.Include.ALWAYS)
  public record FieldDetail(
      JsonNode value,
      /** 1-based page the model says the value is on (null when not found). */
      Integer page,
      /** Text copied from the document that contains the value. */
      String quote,
      /** True: the quote was found on that page. False: not found anywhere. Null: not checkable (no value or no text layer). */
      Boolean grounded,
      /** Lowest token probability inside the value, 0..1. */
      Double confidence,
      /** Geometric mean token probability inside the value, 0..1. */
      Double averageProbability) {}

  /**
   * tokenUsage = input + output (kept for existing expressions); costUsd = tokens at the list price of the model
   * (null when the model has no price configured, see Pricing).
   */
  public record Metadata(int tokenUsage, int inputTokens, int outputTokens, Double costUsd, long latencyMs, String model,
      String extractor, int pages, boolean textTruncated) {}

  /** Output: extractedFields keeps the shape of Camunda's own IDP connector, so existing expressions keep working. */
  public record ExtractResult(Map<String, JsonNode> extractedFields, Map<String, FieldDetail> fieldDetails, Metadata metadata) {}
}
