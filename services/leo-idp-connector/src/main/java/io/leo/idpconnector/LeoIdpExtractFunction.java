package io.leo.idpconnector;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.camunda.connector.api.annotation.OutboundConnector;
import io.camunda.connector.api.document.Document;
import io.camunda.connector.api.outbound.OutboundConnectorContext;
import io.camunda.connector.api.outbound.OutboundConnectorFunction;
import com.fasterxml.jackson.databind.JsonNode;
import io.camunda.connector.api.error.ConnectorException;
import io.camunda.connector.api.outbound.JobContext;
import io.leo.idpconnector.Model.ExtractRequest;
import io.leo.idpconnector.Model.ExtractResult;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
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
    inputVariables = {"document", "extractor", "model", "endpoint", "headers", "fields", "leoTemplateId"},
    type = "leo:idp-extract:1")
public class LeoIdpExtractFunction implements OutboundConnectorFunction {
  /** The hub's test process: runs from it are design-time (Extract data, Validate, Compare), not production. */
  static final String DESIGN_PROCESS_ID = "leo-idp-extract-test";

  private final ExtractService service;
  private final IdpMetrics metrics;
  private final ObjectMapper json = new ObjectMapper();

  /**
   * Own mapper on purpose: Spring Boot 4 auto-configures Jackson 3, while the connector SDK still speaks
   * Jackson 2 (com.fasterxml), which is what the runtime hands us.
   */
  public LeoIdpExtractFunction(MeterRegistry registry) {
    Duration timeout = Duration.parse(System.getenv().getOrDefault("LEO_IDP_OPENAI_TIMEOUT", "PT90S"));
    this.service = new ExtractService(json, new OpenAiClient(json, timeout), Pricing.fromEnv());
    this.metrics = new IdpMetrics(registry);
  }

  @Override
  public Object execute(OutboundConnectorContext context) {
    JobContext job = context.getJobContext();
    long t0 = System.nanoTime();
    String attempt = metrics.attempt(job.getElementInstanceKey());
    ExtractRequest req = null;
    try {
      req = context.bindVariables(ExtractRequest.class);
      Document doc = req.document();
      String type = doc.metadata() == null || doc.metadata().getContentType() == null ? "application/pdf" : doc.metadata().getContentType();
      String name = doc.metadata() == null ? null : doc.metadata().getFileName();
      ExtractResult result = service.extract(req, doc.asByteArray(), type, name);
      Model.Metadata m = result.metadata();
      metrics.success(run(job, req), attempt, m.inputTokens(), m.outputTokens(), m.costUsd(), Duration.ofNanos(System.nanoTime() - t0));
      return result;
    } catch (ConnectorException e) {
      metrics.failure(run(job, req), attempt, e.getErrorCode() == null ? "UNKNOWN" : e.getErrorCode(), Duration.ofNanos(System.nanoTime() - t0));
      throw e;
    } catch (RuntimeException e) {
      metrics.failure(run(job, req), attempt, "UNEXPECTED", Duration.ofNanos(System.nanoTime() - t0));
      throw e;
    }
  }

  /**
   * Which template the job runs: the task headers leoTemplateId/leoTemplateVersion that every template published by
   * the hub carries; for the hub's own test runs the variable leoTemplateId (version "draft").
   */
  IdpMetrics.Run run(JobContext job, ExtractRequest req) {
    Map<String, String> headers = job.getCustomHeaders() == null ? Map.of() : job.getCustomHeaders();
    boolean design = DESIGN_PROCESS_ID.equals(job.getBpmnProcessId());
    String templateId = headers.get("leoTemplateId");
    String version = headers.get("leoTemplateVersion");
    if (templateId == null) {
      templateId = variable(job, "leoTemplateId");
      version = design ? "draft" : version;
    }
    String model = req == null || req.model() == null ? "unknown" : req.model();
    String extractor = req == null ? "unknown" : req.multimodal() ? "multimodal" : "pdfBox";
    return new IdpMetrics.Run(templateId == null ? "unknown" : templateId, version == null ? "unknown" : version,
        design ? "design" : "runtime", model, extractor);
  }

  private String variable(JobContext job, String name) {
    try {
      JsonNode v = json.readTree(job.getVariables()).get(name);
      return v == null || v.isNull() ? null : v.asText();
    } catch (Exception e) {
      return null;
    }
  }
}
