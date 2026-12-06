package io.leo.idpconnector;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/** Real PDFs for tests: one text line per array element, one page per call argument. */
final class Pdfs {
  private Pdfs() {}

  static byte[] of(String[]... pages) throws IOException {
    try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      for (String[] lines : pages) {
        PDPage page = new PDPage();
        doc.addPage(page);
        try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
          cs.beginText();
          cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11);
          cs.newLineAtOffset(50, 750);
          for (String l : lines) {
            cs.showText(l);
            cs.newLineAtOffset(0, -16);
          }
          cs.endText();
        }
      }
      doc.save(out);
      return out.toByteArray();
    }
  }

  /** A page with no text at all, like a scan. */
  static byte[] blank() throws IOException {
    try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      doc.addPage(new PDPage());
      doc.save(out);
      return out.toByteArray();
    }
  }

  static final String[] INVOICE_PAGE_1 = {"ACME Components Ltd.", "Invoice No.: INV-2026-0412", "Date: 2026-11-28"};
  static final String[] INVOICE_PAGE_2 = {"Subtotal (USD): 12480.00", "TOTAL (USD): 12480.00"};
}
