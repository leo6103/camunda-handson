package io.leo.idpconnector;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The runtime IDP metrics, one call per job execution (Prometheus names in brackets):
 * <ul>
 *   <li>extractions [leo_idp_extractions_total]: outcome success|failed, error = connector error code ("none" on success),
 *       attempt first|retry (the same element instance seen again: a retried job, so documents are counted once)</li>
 *   <li>tokens [leo_idp_tokens_total]: kind input|output</li>
 *   <li>cost [leo_idp_cost_usd_total]: tokens at list price (Pricing)</li>
 *   <li>duration [leo_idp_extraction_duration_seconds]</li>
 * </ul>
 * Every series carries template_id, template_version, source (runtime = a process built from a template,
 * design = the hub's own test runs) and model. Nothing per document or instance, so the number of series stays small.
 */
public class IdpMetrics {
  public record Run(String templateId, String templateVersion, String source, String model, String extractor) {}

  private final MeterRegistry registry;
  /** Element instances already seen, to tell a retry from a first attempt (bounded, oldest dropped). */
  private final Set<Long> seen = Collections.newSetFromMap(new LinkedHashMap<>(256, .75f, false) {
    @Override protected boolean removeEldestEntry(Map.Entry<Long, Boolean> e) { return size() > 20_000; }
  });

  public IdpMetrics(MeterRegistry registry) {
    this.registry = registry;
  }

  public synchronized String attempt(long elementInstanceKey) {
    return seen.add(elementInstanceKey) ? "first" : "retry";
  }

  public void success(Run run, String attempt, int inputTokens, int outputTokens, Double costUsd, Duration took) {
    count(run, "success", "none", attempt);
    tokens(run, "input", inputTokens);
    tokens(run, "output", outputTokens);
    if (costUsd != null && costUsd > 0)
      Counter.builder("leo.idp.cost.usd").description("Cost of extractions at list price, USD").baseUnit("usd")
          .tags("template_id", run.templateId(), "template_version", run.templateVersion(), "source", run.source(), "model", run.model())
          .register(registry).increment(costUsd);
    timer(run, "success").record(took);
  }

  public void failure(Run run, String attempt, String errorCode, Duration took) {
    count(run, "failed", errorCode, attempt);
    timer(run, "failed").record(took);
  }

  private void count(Run run, String outcome, String error, String attempt) {
    Counter.builder("leo.idp.extractions").description("Executions of leo:idp-extract")
        .tags("template_id", run.templateId(), "template_version", run.templateVersion(), "source", run.source(), "model", run.model(),
            "extractor", run.extractor(), "outcome", outcome, "error", error, "attempt", attempt)
        .register(registry).increment();
  }

  private void tokens(Run run, String kind, int n) {
    if (n <= 0) return;
    Counter.builder("leo.idp.tokens").description("OpenAI tokens used by extractions").baseUnit("tokens")
        .tags("template_id", run.templateId(), "template_version", run.templateVersion(), "source", run.source(), "model", run.model(), "kind", kind)
        .register(registry).increment(n);
  }

  private Timer timer(Run run, String outcome) {
    return Timer.builder("leo.idp.extraction.duration").description("Time of one extraction, model call included")
        .tags("template_id", run.templateId(), "source", run.source(), "outcome", outcome)
        .register(registry);
  }
}
