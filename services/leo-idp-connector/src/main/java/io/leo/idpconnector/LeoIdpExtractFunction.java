package io.leo.idpconnector;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.camunda.connector.api.annotation.OutboundConnector;
import io.camunda.connector.api.document.Document;
import io.camunda.connector.api.outbound.OutboundConnectorContext;
import io.camunda.connector.api.outbound.OutboundConnectorFunction;
import io.leo.idpconnector.Model.ExtractRequest;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Job type {@code leo:idp-extract:1}. Same idea as Camunda's IDP unstructured extraction (text or file to an
 * OpenAI model, JSON out) with three additions: every value comes with the page and a quote that is
 * checked against the document, and with the model's token probability for the value.
 */
@Component
@OutboundConnector(
    name = "Leo IDP extract",
    inputVariables = {"document", "extractor", "model", "endpoint", "headers", "fields"},
    type = "leo:idp-extract:1")
public class LeoIdpExtractFunction implements OutboundConnectorFunction {

  private final ExtractService service;

  /**
   * Own mapper on purpose: Spring Boot 4 auto-configures Jackson 3, while the connector SDK still speaks
   * Jackson 2 (com.fasterxml), which is what the runtime hands us.
   */
  public LeoIdpExtractFunction() {
    ObjectMapper json = new ObjectMapper();
    Duration timeout = Duration.parse(System.getenv().getOrDefault("LEO_IDP_OPENAI_TIMEOUT", "PT90S"));
    this.service = new ExtractService(json, new OpenAiClient(json, timeout));
  }

  @Override
  public Object execute(OutboundConnectorContext context) {
    ExtractRequest req = context.bindVariables(ExtractRequest.class);
    Document doc = req.document();
    String type = doc.metadata() == null || doc.metadata().getContentType() == null ? "application/pdf" : doc.metadata().getContentType();
    String name = doc.metadata() == null ? null : doc.metadata().getFileName();
    return service.extract(req, doc.asByteArray(), type, name);
  }
}
