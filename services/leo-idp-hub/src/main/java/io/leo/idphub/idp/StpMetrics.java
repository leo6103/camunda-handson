package io.leo.idphub.idp;

import com.fasterxml.jackson.databind.JsonNode;
import io.leo.idphub.camunda.CamundaClient;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tags;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Straight-through processing per template, from the engine (not from the connector: the gateway in the generated
 * process is what decides). For every process built here, the element statistics of its definition give
 * [leo_idp_process_documents{route}]:
 * <ul>
 *   <li>straight_through: instances that reached "Data extracted" (End_Extracted)</li>
 *   <li>review: instances that a person has to look at: "Review extraction" (Task_Review, REVIEW layout) or the
 *       ends "Needs a check" / "Extraction failed" (MINIMAL layout)</li>
 *   <li>extraction_failed: the part of review that came from the error boundary</li>
 *   <li>in_flight: the extraction is still running</li>
 * </ul>
 * STP = straight_through / (straight_through + review). These are totals kept by the engine, so they survive hub
 * restarts (gauges, not counters). Refreshed every minute.
 */
@Configuration
@EnableScheduling
public class StpMetrics {
  private static final Logger log = LoggerFactory.getLogger(StpMetrics.class);

  public record Row(String templateId, int templateVersion, String processId, Map<String, Long> routes) {}

  private final Repositories.Deployments deployments;
  private final Repositories.Templates templates;
  private final CamundaClient camunda;
  private final MultiGauge gauge;
  private volatile List<Row> last = List.of();

  public StpMetrics(Repositories.Deployments deployments, Repositories.Templates templates, CamundaClient camunda, MeterRegistry registry) {
    this.deployments = deployments;
    this.templates = templates;
    this.camunda = camunda;
    this.gauge = MultiGauge.builder("leo.idp.process.documents")
        .description("Documents through processes generated from a template, by route (engine element statistics)")
        .register(registry);
  }

  @Scheduled(initialDelayString = "${leo.metrics.stp-initial-delay:PT20S}", fixedDelayString = "${leo.metrics.stp-interval:PT60S}")
  public void scheduled() {
    try {
      refresh();
    } catch (Exception e) {
      log.warn("cannot refresh STP metrics: {}", e.getMessage());
    }
  }

  public List<Row> refresh() {
    Map<UUID, TemplateVersion> versions = new LinkedHashMap<>();
    List<Row> rows = new ArrayList<>();
    for (ProcessDeployment pd : deployments.findAll()) {
      TemplateVersion tv = versions.computeIfAbsent(pd.templateVersionId, id -> templates.findById(id).orElse(null));
      if (tv == null || pd.processDefinitionKey == null) continue;
      Map<String, Long> routes = routes(camunda.elementStatistics(pd.processDefinitionKey));
      rows.add(new Row(tv.templateId, tv.version, pd.processId, routes));
    }
    List<MultiGauge.Row<?>> out = new ArrayList<>();
    for (Row r : rows)
      r.routes().forEach((route, n) -> out.add(MultiGauge.Row.of(Tags.of("template_id", r.templateId(),
          "template_version", String.valueOf(r.templateVersion()), "process_id", r.processId(), "route", route), n)));
    gauge.register(out, true);
    last = rows;
    return rows;
  }

  public List<Row> last() {
    return last;
  }

  /** Element statistics -> documents per route. An element counts every instance that entered it. */
  static Map<String, Long> routes(JsonNode stats) {
    Map<String, Long> byElement = new LinkedHashMap<>();
    for (JsonNode e : stats.path("items"))
      byElement.put(e.path("elementId").asText(),
          e.path("active").asLong() + e.path("completed").asLong() + e.path("canceled").asLong() + e.path("incidents").asLong());
    Map<String, Long> routes = new LinkedHashMap<>();
    routes.put("straight_through", byElement.getOrDefault("End_Extracted", 0L));
    routes.put("review", byElement.getOrDefault("Task_Review", 0L) + byElement.getOrDefault("End_NeedsCheck", 0L) + byElement.getOrDefault("End_Failed", 0L));
    routes.put("extraction_failed", byElement.getOrDefault("Boundary_Failed", 0L));
    long active = 0;
    for (JsonNode e : stats.path("items")) if ("Task_Extract".equals(e.path("elementId").asText())) active = e.path("active").asLong();
    routes.put("in_flight", active);
    return routes;
  }
}
