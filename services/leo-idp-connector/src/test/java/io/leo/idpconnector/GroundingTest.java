package io.leo.idpconnector;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class GroundingTest {
  final List<String> pages = List.of("ACME Components Ltd.\nInvoice No.: INV-2026-0412\nDate: 2026-11-28",
      "Subtotal (USD):   12480.00\nTOTAL (USD):  12480.00");

  @Test
  void quoteOnTheStatedPageIsGrounded() {
    var g = Grounding.check("Invoice No.: INV-2026-0412", 1, pages);
    assertThat(g.grounded()).isTrue();
    assertThat(g.page()).isEqualTo(1);
  }

  @Test
  void quoteOnAnotherPageIsGroundedAndThePageIsCorrected() {
    var g = Grounding.check("TOTAL (USD): 12480.00", 1, pages);
    assertThat(g.grounded()).isTrue();
    assertThat(g.page()).isEqualTo(2);
  }

  @Test
  void aQuoteThatIsNotInTheDocumentIsNotGrounded() {
    var g = Grounding.check("Invoice No.: INV-9999-0000", 1, pages);
    assertThat(g.grounded()).isFalse();
    assertThat(g.page()).isEqualTo(1);
  }

  @Test
  void whitespaceCaseAccentsAndPunctuationDoNotMatter() {
    assertThat(Grounding.check("  invoice   no  inv 2026 0412 ", 1, pages).grounded()).isTrue();
    assertThat(Grounding.check("số hóa đơn: 0099", null, List.of("So hoa don 0099")).grounded()).isTrue();
  }

  @Test
  void nothingToCheckGivesNull() {
    assertThat(Grounding.check(null, 1, pages)).isNull();
    assertThat(Grounding.check("   ", 1, pages)).isNull();
    assertThat(Grounding.check("!!!", 1, pages)).isNull();
    assertThat(Grounding.check("INV-1", 1, List.of(""))).isNull();
    assertThat(Grounding.check("INV-1", 1, List.of())).isNull();
  }

  @Test
  void aPageNumberOutsideTheDocumentFallsBackToASearch() {
    assertThat(Grounding.check("Date: 2026-11-28", 9, pages).page()).isEqualTo(1);
  }
}
