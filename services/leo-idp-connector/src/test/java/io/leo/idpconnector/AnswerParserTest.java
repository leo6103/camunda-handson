package io.leo.idpconnector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import io.camunda.connector.api.error.ConnectorException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AnswerParserTest {
  static final com.fasterxml.jackson.databind.ObjectMapper JSON = FakeOpenAi.JSON;

  Map<String, AnswerParser.Raw> parse(String content, String lowText, double lowProb, int chunk) throws Exception {
    try (FakeOpenAi f = new FakeOpenAi()) {
      f.answer(content, lowText, lowProb, chunk);
      JsonNode choice = JSON.readTree(f.body).path("choices").path(0);
      return AnswerParser.parse(JSON, content, choice.path("logprobs"));
    }
  }

  static final String ANSWER = "{\"fields\": {\"invoiceNumber\": {\"value\": \"INV-2026-0412\", \"page\": 1, \"quote\": \"Invoice No.: INV-2026-0412\"}, "
      + "\"total\": {\"value\": 12480.5, \"page\": 2, \"quote\": \"TOTAL (USD): 12480.00\"}, "
      + "\"po\": {\"value\": null, \"page\": null, \"quote\": null}}}";

  @Test
  void readsValuesPagesAndQuotes() throws Exception {
    var r = parse(ANSWER, null, 1, 4);
    assertThat(r.get("invoiceNumber").value().asText()).isEqualTo("INV-2026-0412");
    assertThat(r.get("invoiceNumber").page()).isEqualTo(1);
    assertThat(r.get("invoiceNumber").quote()).isEqualTo("Invoice No.: INV-2026-0412");
    assertThat(r.get("total").value().decimalValue()).isEqualByComparingTo("12480.5");
    assertThat(r.get("po").value().isNull()).isTrue();
    assertThat(r.get("po").page()).isNull();
  }

  @Test
  void confidenceIsTheLowestProbabilityInsideTheValueOnly() throws Exception {
    // the quote repeats the number but only the value's tokens count; the low token is inside the value
    var r = parse(ANSWER, "2026-0412\", \"page", 0.5, 4);
    assertThat(r.get("invoiceNumber").minProbability()).isEqualTo(0.5);
    assertThat(r.get("invoiceNumber").averageProbability()).isBetween(0.5, 1.0);
    assertThat(r.get("total").minProbability()).isGreaterThan(0.999);
    assertThat(r.get("po").minProbability()).isGreaterThan(0.999);
  }

  @Test
  void aLowTokenInTheQuoteDoesNotLowerTheValue() throws Exception {
    var r = parse(ANSWER, "\"quote\": \"Invoice No.: INV", 0.1, 3);
    assertThat(r.get("invoiceNumber").minProbability()).isGreaterThan(0.999);
  }

  @Test
  void multiByteTextKeepsTheTokenMappingExact() throws Exception {
    String answer = "{\"fields\": {\"supplier\": {\"value\": \"Công ty Cổ phần Điện máy Việt\", \"page\": 1, \"quote\": \"Công ty Cổ phần Điện máy Việt\"}, "
        + "\"no\": {\"value\": \"A1\", \"page\": 1, \"quote\": \"A1\"}}}";
    // 5-byte chunks cut accented characters in half; the low token sits inside "Điện"
    var r = parse(answer, "Điện", 0.25, 5);
    assertThat(r.get("supplier").minProbability()).isEqualTo(0.25);
    assertThat(r.get("no").minProbability()).isGreaterThan(0.999);
  }

  @Test
  void withoutLogprobsTheValuesStillParse() throws Exception {
    var r = AnswerParser.parse(JSON, ANSWER, null);
    assertThat(r.get("invoiceNumber").minProbability()).isNull();
    assertThat(r.get("invoiceNumber").value().asText()).isEqualTo("INV-2026-0412");
  }

  @Test
  void answersThatAreNotTheExpectedShapeAreRejected() {
    for (String bad : new String[] {"not json at all", "[]", "{\"fields\": 3}", "{\"other\": {}}", ""})
      assertThatThrownBy(() -> AnswerParser.parse(JSON, bad, null))
          .as(bad).isInstanceOf(ConnectorException.class).hasMessageContaining("did not answer");
  }

  @Test
  void aFieldThatIsNotAnObjectBecomesEmptyInsteadOfBreakingTheRest() throws Exception {
    var r = AnswerParser.parse(JSON, "{\"fields\": {\"a\": \"oops\", \"b\": {\"value\": 1}}}", null);
    assertThat(r.get("a").value()).isNull();
    assertThat(r.get("b").value().asInt()).isEqualTo(1);
  }
}
