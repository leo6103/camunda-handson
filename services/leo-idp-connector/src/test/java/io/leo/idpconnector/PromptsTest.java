package io.leo.idpconnector;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.leo.idpconnector.Model.FieldSpec;
import java.util.List;
import org.junit.jupiter.api.Test;

class PromptsTest {

  @Test
  void aFieldWithoutRulesReadsExactlyAsBefore() {
    String text = Prompts.fieldList(List.of(new FieldSpec("invoiceNumber", "STRING", "The invoice number", true)));
    assertThat(text).isEqualTo("Fields to extract:\n- invoiceNumber (STRING), required: The invoice number\n");
  }

  @Test
  void allowedValuesAndPatternAreToldToTheModel() {
    String text = Prompts.fieldList(List.of(
        new FieldSpec("status", "STRING", "Payment status", false, null, List.of("Paid", "Unpaid")),
        new FieldSpec("reference", "STRING", "The reference", true, "^INV-[0-9]+$", null)));
    assertThat(text).contains("- status (STRING): Payment status Expected values: Paid | Unpaid; write it as one of them when the document means one of them, otherwise return what the document states.")
        .contains("- reference (STRING), required: The reference Usual format (regular expression): ^INV-[0-9]+$; if the document states it differently, return it as printed.")
        .doesNotContain("Use null if none");
  }

  @Test
  void theHubsFieldsJsonBindsWithAndWithoutRules() throws Exception {
    ObjectMapper json = new ObjectMapper();
    FieldSpec[] fields = json.readValue("[{\"name\":\"a\",\"type\":\"STRING\",\"prompt\":\"p\",\"required\":true},"
        + "{\"name\":\"b\",\"type\":\"STRING\",\"prompt\":\"p\",\"required\":false,\"pattern\":\"^x$\",\"allowedValues\":[\"x\"]}]", FieldSpec[].class);
    assertThat(fields[0].pattern()).isNull();
    assertThat(fields[0].allowedValues()).isNull();
    assertThat(fields[1].pattern()).isEqualTo("^x$");
    assertThat(fields[1].allowedValues()).containsExactly("x");
  }
}
