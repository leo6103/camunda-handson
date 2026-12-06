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
    assertThat(text).contains("- status (STRING): Payment status Allowed values: Paid | Unpaid. Use null if none of them applies.")
        .contains("- reference (STRING), required: The reference The value must match the regular expression ^INV-[0-9]+$.");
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
