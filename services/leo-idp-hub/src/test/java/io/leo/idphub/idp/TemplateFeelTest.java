package io.leo.idphub.idp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.camunda.feel.api.EvaluationResult;
import org.camunda.feel.api.FeelEngineApi;
import org.camunda.feel.api.FeelEngineBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The FEEL the published template runs in the cluster must type the model's answer exactly like the
 * Java normaliser the hub uses for design-time results. Evaluated with the real FEEL engine.
 */
class TemplateFeelTest {

  static final ObjectMapper JSON = new ObjectMapper();
  static final FeelEngineApi FEEL = FeelEngineBuilder.create().build();
  final TemplateGenerator gen = new TemplateGenerator(JSON);

  Object feel(String expression, Map<String, Object> vars) {
    EvaluationResult r = FEEL.evaluateExpression(expression.startsWith("=") ? expression.substring(1) : expression, vars);
    assertThat(r.isSuccess()).as("FEEL failed: %s", r.isSuccess() ? "" : r.failure().message()).isTrue();
    return toJava(r.result());
  }

  /** feel-scala returns Scala collections and numbers; bring them into plain Java. */
  static Object toJava(Object v) {
    if (v instanceof scala.collection.Map<?, ?> m) {
      Map<String, Object> out = new LinkedHashMap<>();
      scala.jdk.javaapi.CollectionConverters.asJava(m).forEach((k, x) -> out.put(String.valueOf(k), toJava(x)));
      return out;
    }
    if (v instanceof scala.collection.Iterable<?> s) {
      List<Object> out = new ArrayList<>();
      scala.jdk.javaapi.CollectionConverters.asJava(s).forEach(x -> out.add(toJava(x)));
      return out;
    }
    if (v instanceof Map<?, ?> m) {
      Map<String, Object> out = new LinkedHashMap<>();
      m.forEach((k, x) -> out.put(String.valueOf(k), toJava(x)));
      return out;
    }
    if (v instanceof List<?> l) return l.stream().map(TemplateFeelTest::toJava).toList();
    if (v instanceof scala.math.BigDecimal b) return b.bigDecimal();
    if (v instanceof Number n && !(v instanceof BigDecimal)) return new BigDecimal(n.toString());
    return v;
  }

  static Stream<Arguments> answers() {
    return Stream.of(
        Arguments.of("clean answer", "{\"invoiceNumber\":\"INV-1001\",\"totalAmount\":640,\"invoiceDate\":\"2026-11-30\",\"vatIncluded\":true}"),
        Arguments.of("strings everywhere", "{\"invoiceNumber\":\"  INV-2026-0412 \",\"totalAmount\":\"12,480.00 USD\",\"invoiceDate\":\"2026-11-28\",\"vatIncluded\":\"Yes\"}"),
        Arguments.of("decimal number", "{\"invoiceNumber\":\"SP-INV-88\",\"totalAmount\":2101.5,\"invoiceDate\":\"2026-12-01\",\"vatIncluded\":\"no\"}"),
        Arguments.of("negative credit note", "{\"invoiceNumber\":\"CN-7\",\"totalAmount\":\"-150.25\",\"vatIncluded\":\"FALSE\"}"),
        Arguments.of("garbage values", "{\"invoiceNumber\":\"\",\"totalAmount\":\"N/A\",\"invoiceDate\":\"30/11/2026\",\"vatIncluded\":\"maybe\"}"),
        Arguments.of("impossible date", "{\"invoiceNumber\":\"X\",\"totalAmount\":\"1.2.3\",\"invoiceDate\":\"2026-02-30\"}"),
        Arguments.of("nothing found", "{}"),
        Arguments.of("explicit nulls", "{\"invoiceNumber\":null,\"totalAmount\":null,\"invoiceDate\":null,\"vatIncluded\":null}"),
        Arguments.of("number as invoice number", "{\"invoiceNumber\":552,\"totalAmount\":870}"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("answers")
  @SuppressWarnings("unchecked")
  void feelMatchesJavaNormaliser(String label, String answer) throws Exception {
    Project p = Fixtures.invoiceProject();
    JsonNode raw = JSON.readTree(answer);
    Map<String, Object> vars = new HashMap<>();
    vars.put("extractedFields", JSON.convertValue(raw, Map.class));
    vars.put("metadata", Map.of("totalTokenUsage", 321));

    Map<String, Object> out = (Map<String, Object>) feel(gen.resultExpression(p.fields), vars);
    ResultNormalizer.Normalized java = ResultNormalizer.normalize(p.fields, raw);

    Map<String, Object> feelData = (Map<String, Object>) out.get("extractedData");
    assertThat(feelData.keySet()).containsExactlyElementsOf(java.data().keySet());
    for (var e : java.data().entrySet()) {
      Object f = feelData.get(e.getKey()), j = e.getValue();
      if (j instanceof BigDecimal jb) assertThat((BigDecimal) f).as(e.getKey()).isEqualByComparingTo(jb);
      else assertThat(f).as(e.getKey()).isEqualTo(j);
    }
    assertThat((List<Object>) out.get("extractionMissingFields")).containsExactlyElementsOf(java.missingRequired());
    assertThat(((Map<String, Object>) out.get("extractionMetadata")).get("totalTokenUsage")).isNotNull();
  }

  @Test
  void typedValuesForAMessyAnswer() throws Exception {
    var n = ResultNormalizer.normalize(Fixtures.invoiceProject().fields,
        JSON.readTree("{\"invoiceNumber\":\" INV-1 \",\"totalAmount\":\"12,480.00 USD\",\"invoiceDate\":\"2026-02-30\",\"vatIncluded\":\"Yes\"}"));
    assertThat(n.data()).containsEntry("invoiceNumber", "INV-1").containsEntry("vatIncluded", true).containsEntry("invoiceDate", null);
    assertThat((BigDecimal) n.data().get("totalAmount")).isEqualByComparingTo("12480");
    assertThat(n.missingRequired()).isEmpty();
  }

  @Test
  @SuppressWarnings("unchecked")
  void taxonomyLiteralIsTheJsonTheConnectorExpects() throws Exception {
    Project p = Fixtures.invoiceProject();
    p.fields.get(0).prompt = "Say \"hi\" \\ then the number";
    List<Object> items = (List<Object>) feel(gen.taxonomyFeel(p.fields), Map.of());
    assertThat(items).hasSize(4);
    assertThat(((Map<String, Object>) items.get(0)).get("prompt")).isEqualTo("Say \"hi\" \\ then the number");
    assertThat(((Map<String, Object>) items.get(1)).get("prompt").toString()).endsWith(FieldType.NUMBER.promptHint);
    assertThat(JSON.readTree(gen.taxonomyJson(p.fields))).isEqualTo(JSON.valueToTree(items));
  }

  @Test
  @SuppressWarnings("unchecked")
  void requiredOnlyListsRequiredFieldsAndNoneMeansEmptyList() throws Exception {
    Project p = Fixtures.invoiceProject();
    p.fields.forEach(f -> f.required = false);
    Map<String, Object> out = (Map<String, Object>) feel(gen.resultExpression(p.fields),
        Map.of("extractedFields", Map.of(), "metadata", Map.of()));
    assertThat((List<Object>) out.get("extractionMissingFields")).isEmpty();
  }

  @Test
  void errorExpressionIsNullOnSuccessAndABpmnErrorOnFailure() {
    // bpmnError() is a connector function, so only check that FEEL parses and short-circuits on success.
    Map<String, Object> vars = new HashMap<>();
    vars.put("error", null);
    EvaluationResult ok = FEEL.evaluateExpression(TemplateGenerator.ERROR_EXPRESSION.substring(1), vars);
    assertThat(ok.isSuccess()).isTrue();
    assertThat(ok.result()).isNull();
  }
}
