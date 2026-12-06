package io.leo.idpconnector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.camunda.connector.api.outbound.JobContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MetricsTest {

  @Test
  void costIsTokensAtTheListPriceOfTheModel() {
    Pricing p = Pricing.parse("gpt-4.1=2.00/8.00, gpt-4.1-mini=0.40/1.60");
    // 1,000 input at $2/M + 500 output at $8/M = 0.002 + 0.004
    assertThat(p.cost("gpt-4.1", 1000, 500)).isEqualTo(0.006);
    assertThat(p.cost("gpt-4.1-mini", 1_000_000, 1_000_000)).isEqualTo(2.0);
    assertThat(p.cost("claude", 10, 10)).isNull();
    assertThat(Pricing.parse(Pricing.DEFAULT).knows("gpt-4o-mini")).isTrue();
    assertThatThrownBy(() -> Pricing.parse("gpt-4.1=2.00")).isInstanceOf(RuntimeException.class);
  }

  @Test
  void aRetryIsCountedAsARetryAndTokensAndCostAddUpPerTemplate() {
    SimpleMeterRegistry reg = new SimpleMeterRegistry();
    IdpMetrics m = new IdpMetrics(reg);
    IdpMetrics.Run run = new IdpMetrics.Run("leo-idp-invoices-1234abcd", "3", "runtime", "gpt-4.1", "pdfBox");
    String first = m.attempt(42);
    m.failure(run, first, "OPENAI_UNREACHABLE", Duration.ofMillis(10));
    String second = m.attempt(42);
    m.success(run, second, 1000, 500, 0.006, Duration.ofMillis(900));
    m.success(run, m.attempt(43), 200, 100, 0.0012, Duration.ofMillis(800));

    assertThat(first).isEqualTo("first");
    assertThat(second).isEqualTo("retry");
    assertThat(reg.get("leo.idp.extractions").tags("outcome", "failed", "error", "OPENAI_UNREACHABLE", "attempt", "first").counter().count()).isEqualTo(1);
    assertThat(reg.get("leo.idp.extractions").tags("outcome", "success", "attempt", "retry").counter().count()).isEqualTo(1);
    assertThat(reg.get("leo.idp.extractions").tags("outcome", "success", "attempt", "first").counter().count()).isEqualTo(1);
    assertThat(reg.get("leo.idp.tokens").tags("kind", "input", "template_id", "leo-idp-invoices-1234abcd").counter().count()).isEqualTo(1200);
    assertThat(reg.get("leo.idp.tokens").tags("kind", "output").counter().count()).isEqualTo(600);
    assertThat(reg.get("leo.idp.cost.usd").tags("template_version", "3").counter().count()).isEqualTo(0.0072, org.assertj.core.data.Offset.offset(1e-9));
  }

  @Test
  void theTemplateComesFromTheTaskHeadersAndTestRunsAreDesignTime() {
    LeoIdpExtractFunction f = new LeoIdpExtractFunction(new SimpleMeterRegistry());
    Model.ExtractRequest req = new Model.ExtractRequest(null, "pdfBox", "gpt-4.1", "http://x", "{}", java.util.List.of());

    IdpMetrics.Run runtime = f.run(job("invoice-intake", Map.of("leoTemplateId", "leo-idp-inv-1", "leoTemplateVersion", "2"), "{}"), req);
    assertThat(runtime).isEqualTo(new IdpMetrics.Run("leo-idp-inv-1", "2", "runtime", "gpt-4.1", "pdfBox"));

    IdpMetrics.Run design = f.run(job(LeoIdpExtractFunction.DESIGN_PROCESS_ID, Map.of(), "{\"leoTemplateId\":\"leo-idp-inv-1\"}"), req);
    assertThat(design).isEqualTo(new IdpMetrics.Run("leo-idp-inv-1", "draft", "design", "gpt-4.1", "pdfBox"));

    IdpMetrics.Run old = f.run(job("someone-elses-process", Map.of(), "{}"), null);
    assertThat(old.templateId()).isEqualTo("unknown");
    assertThat(old.source()).isEqualTo("runtime");
  }

  static JobContext job(String processId, Map<String, String> headers, String variables) {
    return new JobContext() {
      public long getJobKey() { return 1; }
      public Map<String, String> getCustomHeaders() { return headers; }
      public String getVariables() { return variables; }
      public String getType() { return "leo:idp-extract:1"; }
      public long getProcessInstanceKey() { return 2; }
      public String getBpmnProcessId() { return processId; }
      public int getProcessDefinitionVersion() { return 1; }
      public long getProcessDefinitionKey() { return 3; }
      public String getElementId() { return "Task_Extract"; }
      public long getElementInstanceKey() { return 4; }
      public String getTenantId() { return "<default>"; }
    };
  }
}
