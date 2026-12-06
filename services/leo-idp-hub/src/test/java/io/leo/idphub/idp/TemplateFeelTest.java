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

  static final double THRESHOLD = 0.9;

  /** (label, raw extractedFields, fieldDetails, expected low-confidence fields) */
  static Stream<Arguments> answers() {
    String sure = "{\"value\":\"x\",\"page\":1,\"quote\":\"q\",\"grounded\":true,\"confidence\":0.99,\"averageProbability\":0.99}";
    String d = "{\"invoiceNumber\":" + sure + ",\"totalAmount\":" + sure + ",\"invoiceDate\":" + sure + ",\"vatIncluded\":" + sure + "}";
    return Stream.of(
        Arguments.of("clean answer", "{\"invoiceNumber\":\"INV-1001\",\"totalAmount\":640,\"invoiceDate\":\"2026-11-30\",\"vatIncluded\":true}", d),
        Arguments.of("strings everywhere", "{\"invoiceNumber\":\"  INV-2026-0412 \",\"totalAmount\":\"12,480.00 USD\",\"invoiceDate\":\"2026-11-28\",\"vatIncluded\":\"Yes\"}", d),
        Arguments.of("decimal number", "{\"invoiceNumber\":\"SP-INV-88\",\"totalAmount\":2101.5,\"invoiceDate\":\"2026-12-01\",\"vatIncluded\":\"no\"}", d),
        Arguments.of("negative credit note", "{\"invoiceNumber\":\"CN-7\",\"totalAmount\":\"-150.25\",\"vatIncluded\":\"FALSE\"}", d),
        Arguments.of("garbage values", "{\"invoiceNumber\":\"\",\"totalAmount\":\"N/A\",\"invoiceDate\":\"30/11/2026\",\"vatIncluded\":\"maybe\"}", d.replace("0.99", "0.2")),
        Arguments.of("impossible date", "{\"invoiceNumber\":\"X\",\"totalAmount\":\"1.2.3\",\"invoiceDate\":\"2026-02-30\"}", d),
        Arguments.of("nothing found", "{}", "{}"),
        Arguments.of("explicit nulls", "{\"invoiceNumber\":null,\"totalAmount\":null,\"invoiceDate\":null,\"vatIncluded\":null}", d),
        Arguments.of("number as invoice number", "{\"invoiceNumber\":552,\"totalAmount\":870}", d),
        // the review rule: unsure or ungrounded values, only where a value exists
        Arguments.of("unsure total", "{\"invoiceNumber\":\"A\",\"totalAmount\":10}",
            "{\"invoiceNumber\":" + sure + ",\"totalAmount\":" + sure.replace("0.99,\"average", "0.62,\"average") + "}"),
        Arguments.of("quote not in the document", "{\"invoiceNumber\":\"A\",\"totalAmount\":10}",
            "{\"invoiceNumber\":" + sure.replace("true", "false") + ",\"totalAmount\":" + sure + "}"),
        Arguments.of("exactly at the threshold is fine", "{\"invoiceNumber\":\"A\",\"totalAmount\":10}",
            "{\"invoiceNumber\":" + sure.replace("0.99,\"average", "0.9,\"average") + ",\"totalAmount\":" + sure + "}"),
        Arguments.of("grounded unknown and no confidence", "{\"invoiceNumber\":\"A\",\"totalAmount\":10}",
            "{\"invoiceNumber\":{\"value\":\"A\",\"grounded\":null,\"confidence\":null},\"totalAmount\":" + sure + "}"),
        Arguments.of("low confidence on a null value is not a review", "{\"invoiceNumber\":null,\"totalAmount\":10}",
            "{\"invoiceNumber\":" + sure.replace("0.99,\"average", "0.1,\"average") + ",\"totalAmount\":" + sure + "}"),
        Arguments.of("every field doubtful", "{\"invoiceNumber\":\"A\",\"totalAmount\":10,\"invoiceDate\":\"2026-01-01\",\"vatIncluded\":true}", d.replace("0.99", "0.5")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("answers")
  @SuppressWarnings("unchecked")
  void feelMatchesJavaNormaliser(String label, String answer, String details) throws Exception {
    Project p = Fixtures.invoiceProject();
    JsonNode raw = JSON.readTree(answer), det = JSON.readTree(details);
    Map<String, Object> vars = new HashMap<>();
    vars.put("extractedFields", JSON.convertValue(raw, Map.class));
    vars.put("fieldDetails", JSON.convertValue(det, Map.class));
    vars.put("metadata", Map.of("tokenUsage", 321));

    Map<String, Object> out = (Map<String, Object>) feel(gen.resultExpression(p.fields, THRESHOLD), vars);
    ResultNormalizer.Normalized java = ResultNormalizer.normalize(p.fields, raw);

    Map<String, Object> feelData = (Map<String, Object>) out.get("extractedData");
    assertThat(feelData.keySet()).containsExactlyElementsOf(java.data().keySet());
    for (var e : java.data().entrySet()) {
      Object f = feelData.get(e.getKey()), j = e.getValue();
      if (j instanceof BigDecimal jb) assertThat((BigDecimal) f).as(e.getKey()).isEqualByComparingTo(jb);
      else assertThat(f).as(e.getKey()).isEqualTo(j);
    }
    assertThat((List<Object>) out.get("extractionMissingFields")).containsExactlyElementsOf(java.missingRequired());
    assertThat((List<Object>) out.get("extractionLowConfidenceFields"))
        .as("FEEL and Java must flag the same fields")
        .containsExactlyElementsOf(ResultNormalizer.lowConfidence(p.fields, java.data(), det, THRESHOLD));
    assertThat(((Map<String, Object>) out.get("extractionMetadata")).get("tokenUsage")).isNotNull();
    assertThat(out.get("extractionDetails")).isNotNull();
  }

  static Stream<Arguments> ruledAnswers() {
    return Stream.of(
        Arguments.of("everything fits", "{\"reference\":\"INV-1001\",\"status\":\"paid\",\"note\":\"x\",\"total\":5}"),
        Arguments.of("pattern broken", "{\"reference\":\"INV-X\",\"status\":\"Paid\"}"),
        Arguments.of("padding is trimmed before the check", "{\"reference\":\"INV-1001 \",\"status\":\"Unpaid\"}"),
        Arguments.of("value not in the list", "{\"reference\":\"INV-2\",\"status\":\"Pending\"}"),
        Arguments.of("both broken", "{\"reference\":\"nope\",\"status\":\"maybe\"}"),
        Arguments.of("allowed value in other case and padded", "{\"reference\":\"INV-2\",\"status\":\"  UNPAID \"}"),
        Arguments.of("empty is not invalid (required handles it)", "{\"reference\":\"\",\"status\":null}"),
        Arguments.of("nothing found", "{}"),
        Arguments.of("a number where a string is expected", "{\"reference\":552,\"status\":1}"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("ruledAnswers")
  @SuppressWarnings("unchecked")
  void ruleChecksInFeelMatchJava(String label, String answer) throws Exception {
    Project p = Fixtures.ruledProject();
    JsonNode raw = JSON.readTree(answer);
    Map<String, Object> vars = new HashMap<>();
    vars.put("extractedFields", JSON.convertValue(raw, Map.class));
    vars.put("fieldDetails", Map.of());
    vars.put("metadata", Map.of());
    Map<String, Object> out = (Map<String, Object>) feel(gen.resultExpression(p.fields, THRESHOLD), vars);
    ResultNormalizer.Normalized java = ResultNormalizer.normalize(p.fields, raw);
    assertThat((List<Object>) out.get("extractionInvalidFields")).as("FEEL and Java must flag the same fields")
        .containsExactlyElementsOf(ResultNormalizer.invalid(p.fields, java.data()));
    assertThat((List<Object>) out.get("extractionMissingFields")).containsExactlyElementsOf(java.missingRequired());
  }

  @Test
  @SuppressWarnings("unchecked")
  void noRulesMeansNoInvalidFields() throws Exception {
    Map<String, Object> out = (Map<String, Object>) feel(gen.resultExpression(Fixtures.invoiceProject().fields, THRESHOLD),
        Map.of("extractedFields", Map.of("invoiceNumber", "A"), "fieldDetails", Map.of(), "metadata", Map.of()));
    assertThat((List<Object>) out.get("extractionInvalidFields")).isEmpty();
  }

  @Test
  @SuppressWarnings("unchecked")
  void aPatternWithQuotesAndBackslashesSurvivesTheFeelLiteral() throws Exception {
    Project p = Fixtures.ruledProject();
    p.fields.get(0).pattern = "^\"[A-Z]\\d+\"$";
    Map<String, Object> ok = (Map<String, Object>) feel(gen.resultExpression(p.fields, THRESHOLD),
        Map.of("extractedFields", Map.of("reference", "\"A12\""), "fieldDetails", Map.of(), "metadata", Map.of()));
    assertThat((List<Object>) ok.get("extractionInvalidFields")).isEmpty();
    Map<String, Object> bad = (Map<String, Object>) feel(gen.resultExpression(p.fields, THRESHOLD),
        Map.of("extractedFields", Map.of("reference", "A12"), "fieldDetails", Map.of(), "metadata", Map.of()));
    assertThat((List<Object>) bad.get("extractionInvalidFields")).containsExactly("reference");
  }

  @Test
  @SuppressWarnings("unchecked")
  void theReviewRuleFlagsWhatItShould() throws Exception {
    Project p = Fixtures.invoiceProject();
    String sure = "{\"grounded\":true,\"confidence\":0.99}";
    Map<String, Object> vars = Map.of(
        "extractedFields", JSON.convertValue(JSON.readTree("{\"invoiceNumber\":\"A\",\"totalAmount\":10,\"invoiceDate\":\"2026-01-01\"}"), Map.class),
        "fieldDetails", JSON.convertValue(JSON.readTree("{\"invoiceNumber\":{\"grounded\":false,\"confidence\":0.99},\"totalAmount\":{\"grounded\":true,\"confidence\":0.5},\"invoiceDate\":" + sure + "}"), Map.class),
        "metadata", Map.of());
    Map<String, Object> out = (Map<String, Object>) feel(gen.resultExpression(p.fields, THRESHOLD), vars);
    assertThat((List<Object>) out.get("extractionLowConfidenceFields")).containsExactly("invoiceNumber", "totalAmount");
    // a stricter threshold flags more, a looser one fewer
    out = (Map<String, Object>) feel(gen.resultExpression(p.fields, 0.4), vars);
    assertThat((List<Object>) out.get("extractionLowConfidenceFields")).containsExactly("invoiceNumber");
    out = (Map<String, Object>) feel(gen.resultExpression(p.fields, 1.0), vars);
    assertThat((List<Object>) out.get("extractionLowConfidenceFields")).containsExactly("invoiceNumber", "totalAmount", "invoiceDate");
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
  void fieldsLiteralIsTheJsonTheConnectorExpects() throws Exception {
    Project p = Fixtures.invoiceProject();
    p.fields.get(0).prompt = "Say \"hi\" \\ then the number";
    List<Object> items = (List<Object>) feel(gen.fieldsFeel(p.fields), Map.of());
    assertThat(items).hasSize(4);
    Map<String, Object> first = (Map<String, Object>) items.get(0);
    assertThat(first).containsEntry("name", "invoiceNumber").containsEntry("type", "STRING").containsEntry("required", true)
        .containsEntry("prompt", "Say \"hi\" \\ then the number");
    assertThat(((Map<String, Object>) items.get(1)).get("type")).isEqualTo("NUMBER");
    assertThat(JSON.readTree(gen.fieldsJson(p.fields))).isEqualTo(JSON.valueToTree(items));
  }

  @Test
  @SuppressWarnings("unchecked")
  void requiredOnlyListsRequiredFieldsAndNoneMeansEmptyList() throws Exception {
    Project p = Fixtures.invoiceProject();
    p.fields.forEach(f -> f.required = false);
    Map<String, Object> out = (Map<String, Object>) feel(gen.resultExpression(p.fields, THRESHOLD),
        Map.of("extractedFields", Map.of(), "fieldDetails", Map.of(), "metadata", Map.of()));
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
