package io.leo.idphub.idp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.leo.idphub.idp.ResultNormalizer.FieldValidation;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The per-field verdict a reviewer sees: OK, EMPTY (nothing to check) or REVIEW with the reasons. */
class ResultNormalizerTest {

  static final ObjectMapper JSON = new ObjectMapper();

  Map<String, FieldValidation> verdict(String answer, String details, double threshold) throws Exception {
    Project p = Fixtures.ruledProject();
    var n = ResultNormalizer.normalize(p.fields, JSON.readTree(answer));
    return ResultNormalizer.validation(p.fields, n.data(), JSON.readTree(details), threshold);
  }

  static final String SURE = "{\"grounded\":true,\"confidence\":0.99}";

  @Test
  void aCleanAnswerIsOkAndAnOptionalGapIsEmpty() throws Exception {
    var v = verdict("{\"reference\":\"INV-7\",\"status\":\"paid\",\"total\":12}",
        "{\"reference\":" + SURE + ",\"status\":" + SURE + ",\"total\":" + SURE + "}", 0.9);
    assertThat(v.get("reference").status()).isEqualTo("OK");
    assertThat(v.get("status").status()).isEqualTo("OK");
    assertThat(v.get("note")).isEqualTo(new FieldValidation("EMPTY", java.util.List.of()));
    assertThat(ResultNormalizer.needsReview(v)).isFalse();
  }

  @Test
  void aMissingRequiredFieldNeedsReview() throws Exception {
    var v = verdict("{\"status\":\"Paid\"}", "{}", 0.9);
    assertThat(v.get("reference")).isEqualTo(new FieldValidation("REVIEW", java.util.List.of(ResultNormalizer.REQUIRED_MISSING)));
    assertThat(ResultNormalizer.needsReview(v)).isTrue();
  }

  @Test
  void everyReasonIsReportedSeparately() throws Exception {
    // unsure and the quote is not in the document and the value is not allowed
    var v = verdict("{\"reference\":\"INV-7\",\"status\":\"Maybe\"}",
        "{\"reference\":" + SURE + ",\"status\":{\"grounded\":false,\"confidence\":0.4}}", 0.9);
    assertThat(v.get("status").status()).isEqualTo("REVIEW");
    assertThat(v.get("status").reasons()).containsExactly(ResultNormalizer.LOW_CONFIDENCE, ResultNormalizer.QUOTE_NOT_FOUND, ResultNormalizer.NOT_ALLOWED_VALUE);
    assertThat(v.get("reference").status()).isEqualTo("OK");
  }

  @Test
  void aPatternBreakIsInvalidEvenWhenTheModelIsSure() throws Exception {
    var v = verdict("{\"reference\":\"7\"}", "{\"reference\":" + SURE + "}", 0.9);
    assertThat(v.get("reference").reasons()).containsExactly(ResultNormalizer.PATTERN_MISMATCH);
  }

  @Test
  void theVerdictAgreesWithTheThreeListsTheTemplateUses() throws Exception {
    Project p = Fixtures.ruledProject();
    String answer = "{\"reference\":\"bad\",\"status\":\"Paid\",\"total\":3}";
    JsonNode details = JSON.readTree("{\"status\":{\"grounded\":true,\"confidence\":0.5},\"total\":" + SURE + "}");
    var n = ResultNormalizer.normalize(p.fields, JSON.readTree(answer));
    var v = ResultNormalizer.validation(p.fields, n.data(), details, 0.9);
    var flagged = v.entrySet().stream().filter(e -> e.getValue().status().equals("REVIEW")).map(Map.Entry::getKey).toList();
    var lists = new java.util.TreeSet<String>();
    lists.addAll(n.missingRequired());
    lists.addAll(ResultNormalizer.lowConfidence(p.fields, n.data(), details, 0.9));
    lists.addAll(ResultNormalizer.invalid(p.fields, n.data()));
    assertThat(flagged).containsExactlyInAnyOrderElementsOf(lists);
  }

  @Test
  void rulesAreCaseInsensitiveForAllowedValuesAndBlankAllowedListsAreDropped() {
    assertThat(IdpService.cleanAllowed(java.util.Arrays.asList(" Paid ", "paid", "", null, "Unpaid"))).containsExactly("Paid", "Unpaid");
    assertThat(IdpService.cleanAllowed(null)).isEmpty();
  }
}
