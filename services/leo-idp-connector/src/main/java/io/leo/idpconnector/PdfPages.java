package io.leo.idpconnector;

import io.camunda.connector.api.error.ConnectorException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

/** Text of a PDF, page by page, so a quote can be checked against the page the model names. */
public final class PdfPages {
  private PdfPages() {}

  public static List<String> read(byte[] pdf) {
    try (PDDocument doc = Loader.loadPDF(pdf)) {
      List<String> pages = new ArrayList<>();
      PDFTextStripper stripper = new PDFTextStripper();
      stripper.setSortByPosition(true);
      for (int p = 1; p <= doc.getNumberOfPages(); p++) {
        stripper.setStartPage(p);
        stripper.setEndPage(p);
        pages.add(stripper.getText(doc).strip());
      }
      return pages;
    } catch (IOException e) {
      throw new ConnectorException("PDF_UNREADABLE", "Failed to read the PDF: " + e.getMessage(), e);
    }
  }

  public static boolean hasText(List<String> pages) {
    return pages.stream().anyMatch(p -> !p.isBlank());
  }
}
