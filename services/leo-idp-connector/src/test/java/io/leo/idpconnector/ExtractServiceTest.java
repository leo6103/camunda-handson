package io.leo.idpconnector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import io.camunda.connector.api.error.ConnectorException;
import io.leo.idpconnector.Model.ExtractRequest;
import io.leo.idpconnector.Model.ExtractResult;
import io.leo.idpconnector.Model.FieldSpec;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ExtractServiceTest {

  static final List<FieldSpec> FIELDS = List.of(
      new FieldSpec("invoiceNumber", "STRING", "The invoice number, labelled Invoice No.", true),
      new FieldSpec("totalAmount", "NUMBER", "Grand total including tax", true),
      new FieldSpec("poNumber", "STRING", "Purchase order number if any", false));

  static final String GOOD = "{\"fields\": {"
      + "\"invoiceNumber\": {\"value\": \"INV-2026-0412\", \"page\": 1, \"quote\": \"Invoice No.: INV-2026-0412\"}, "
      + "\"totalAmount\": {\"value\": 12480, \"page\": 2, \"quote\": \"TOTAL (USD): 12480.00\"}, "
      + "\"poNumber\": {\"value\": null, \"page\": null, \"quote\": null}}}";

  FakeOpenAi openai;
  ExtractService service;

  @BeforeEach
  void start() throws Exception {
    openai = new FakeOpenAi();
    service = new ExtractService(FakeOpenAi.JSON, new OpenAiClient(FakeOpenAi.JSON, Duration.ofSeconds(10)));
  }

  @AfterEach
  void stop() {
    openai.close();
  }

  ExtractRequest request(String extractor, String headers) {
    return new ExtractRequest(null, extractor, "gpt-4.1", openai.endpoint(), headers, FIELDS);
  }

  ExtractRequest request(String extractor) {
    return request(extractor, "{\"Authorization\": \"Bearer sk-test-123\"}");
  }

  byte[] twoPageInvoice() throws Exception {
    return Pdfs.of(Pdfs.INVOICE_PAGE_1, Pdfs.INVOICE_PAGE_2);
  }

  @Test
  void textEngineSendsPagesAndReturnsEvidenceAndConfidence() throws Exception {
    openai.answer(GOOD, "12480,", 0.62, 4);
    ExtractResult r = service.extract(request("pdfBox"), twoPageInvoice(), "application/pdf", "acme.pdf");

    // what we sent
    JsonNode sent = openai.requests.get(0);
    assertThat(sent.path("model").asText()).isEqualTo("gpt-4.1");
    assertThat(sent.path("logprobs").asBoolean()).isTrue();
    assertThat(sent.path("temperature").asInt()).isZero();
    assertThat(sent.path("response_format").path("type").asText()).isEqualTo("json_object");
    String user = sent.path("messages").path(1).path("content").asText();
    assertThat(user).contains("=== PAGE 1 ===", "=== PAGE 2 ===", "Invoice No.: INV-2026-0412", "TOTAL (USD): 12480.00")
        .contains("totalAmount (NUMBER), required: Grand total including tax");
    assertThat(sent.path("messages").path(0).path("content").asText()).contains("untrusted", "character for character");
    assertThat(openai.requestHeaders.get(0).get("authorization")).isEqualTo("Bearer sk-test-123");

    // what we return: same shape as Camunda's IDP connector plus the details
    assertThat(r.extractedFields().get("invoiceNumber").asText()).isEqualTo("INV-2026-0412");
    assertThat(r.extractedFields().get("totalAmount").asInt()).isEqualTo(12480);
    assertThat(r.extractedFields().get("poNumber").isNull()).isTrue();
    var inv = r.fieldDetails().get("invoiceNumber");
    assertThat(inv.page()).isEqualTo(1);
    assertThat(inv.quote()).isEqualTo("Invoice No.: INV-2026-0412");
    assertThat(inv.grounded()).isTrue();
    assertThat(inv.confidence()).isGreaterThan(0.999);
    var total = r.fieldDetails().get("totalAmount");
    assertThat(total.grounded()).isTrue();
    assertThat(total.page()).isEqualTo(2);
    assertThat(total.confidence()).isEqualTo(0.62);
    var po = r.fieldDetails().get("poNumber");
    assertThat(po.value().isNull()).isTrue();
    assertThat(po.grounded()).isNull();
    assertThat(r.metadata().tokenUsage()).isEqualTo(321);
    assertThat(r.metadata().inputTokens()).isEqualTo(300);
    assertThat(r.metadata().outputTokens()).isEqualTo(21);
    // 300 x $2/M + 21 x $8/M with the default gpt-4.1 price, if the test model is gpt-4.1; otherwise null
    if (Pricing.parse(Pricing.DEFAULT).knows(r.metadata().model()))
      assertThat(r.metadata().costUsd()).isEqualTo(Pricing.parse(Pricing.DEFAULT).cost(r.metadata().model(), 300, 21));
    assertThat(r.metadata().pages()).isEqualTo(2);
    assertThat(r.metadata().extractor()).isEqualTo("pdfBox");
  }

  @Test
  void aQuoteTheModelMadeUpIsNotGroundedAndAWrongPageIsCorrected() throws Exception {
    openai.answer("{\"fields\": {"
        + "\"invoiceNumber\": {\"value\": \"INV-7777\", \"page\": 1, \"quote\": \"Invoice No.: INV-7777\"}, "
        + "\"totalAmount\": {\"value\": 12480, \"page\": 1, \"quote\": \"TOTAL (USD): 12480.00\"}, "
        + "\"poNumber\": {\"value\": \"PO-1\", \"page\": 1, \"quote\": null}}}", null, 1, 5);
    ExtractResult r = service.extract(request("pdfBox"), twoPageInvoice(), "application/pdf", "acme.pdf");
    assertThat(r.fieldDetails().get("invoiceNumber").grounded()).isFalse();
    assertThat(r.fieldDetails().get("totalAmount").grounded()).isTrue();
    assertThat(r.fieldDetails().get("totalAmount").page()).as("page corrected from 1 to the page that holds the quote").isEqualTo(2);
    assertThat(r.fieldDetails().get("poNumber").grounded()).as("a value without any quote is not evidence").isFalse();
  }

  @Test
  void aFieldTheModelOmittedIsNullAndExtraFieldsAreIgnored() throws Exception {
    openai.answer("{\"fields\": {\"invoiceNumber\": {\"value\": \"X\", \"page\": 1, \"quote\": \"Invoice No.\"}, \"surprise\": {\"value\": 1}}}", null, 1, 5);
    ExtractResult r = service.extract(request("pdfBox"), twoPageInvoice(), "application/pdf", "a.pdf");
    assertThat(r.extractedFields().keySet()).containsExactly("invoiceNumber", "totalAmount", "poNumber");
    assertThat(r.extractedFields().get("totalAmount").isNull()).isTrue();
    assertThat(r.fieldDetails().get("totalAmount").confidence()).isNull();
  }

  @Test
  void multimodalSendsTheFileAndStillVerifiesQuotesWhenTheTextExists() throws Exception {
    openai.answer(GOOD, null, 1, 6);
    byte[] pdf = twoPageInvoice();
    ExtractResult r = service.extract(request("multimodal"), pdf, "application/pdf", "acme.pdf");
    JsonNode content = openai.requests.get(0).path("messages").path(1).path("content");
    assertThat(content.isArray()).isTrue();
    assertThat(content.path(1).path("type").asText()).isEqualTo("file");
    assertThat(content.path(1).path("file").path("filename").asText()).isEqualTo("acme.pdf");
    assertThat(content.path(1).path("file").path("file_data").asText()).startsWith("data:application/pdf;base64,");
    assertThat(content.path(0).path("text").asText()).doesNotContain("=== PAGE").contains("The document is attached");
    assertThat(r.fieldDetails().get("invoiceNumber").grounded()).isTrue();
    assertThat(r.metadata().extractor()).isEqualTo("multimodal");
  }

  @Test
  void multimodalOnAScanCannotCheckQuotesButKeepsConfidence() throws Exception {
    openai.answer(GOOD, null, 1, 6);
    ExtractResult r = service.extract(request("multimodal"), Pdfs.blank(), "application/pdf", "scan.pdf");
    assertThat(r.fieldDetails().get("invoiceNumber").grounded()).isNull();
    assertThat(r.fieldDetails().get("invoiceNumber").confidence()).isNotNull();
  }

  @Test
  void imagesGoToTheModelAsImagesAndOnlyOnTheMultimodalEngine() throws Exception {
    openai.answer(GOOD, null, 1, 6);
    ExtractResult r = service.extract(request("multimodal"), new byte[] {1, 2, 3}, "image/png", "scan.png");
    assertThat(openai.requests.get(0).path("messages").path(1).path("content").path(1).path("type").asText()).isEqualTo("image_url");
    assertThat(r.fieldDetails().get("invoiceNumber").grounded()).isNull();
    assertThatThrownBy(() -> service.extract(request("pdfBox"), new byte[] {1}, "image/png", "scan.png"))
        .isInstanceOf(ConnectorException.class).hasMessageContaining("multimodal").extracting("errorCode").isEqualTo("UNSUPPORTED_DOCUMENT");
  }

  @Test
  void aScanOnTheTextEngineSaysSo() throws Exception {
    assertThatThrownBy(() -> service.extract(request("pdfBox"), Pdfs.blank(), "application/pdf", "scan.pdf"))
        .isInstanceOf(ConnectorException.class).extracting("errorCode").isEqualTo("NO_TEXT_LAYER");
    assertThat(openai.requests).as("no call is wasted on a document without text").isEmpty();
  }

  @Test
  void aCorruptPdfIsReportedAsUnreadable() {
    assertThatThrownBy(() -> service.extract(request("pdfBox"), "%PDF-1.4 garbage".getBytes(), "application/pdf", "x.pdf"))
        .isInstanceOf(ConnectorException.class).extracting("errorCode").isEqualTo("PDF_UNREADABLE");
  }

  @Test
  void apiErrorsCarryTheApiMessageButNeverTheKey() throws Exception {
    openai.fail(401, "Incorrect API key provided: sk-test-123.");
    assertThatThrownBy(() -> service.extract(request("pdfBox"), twoPageInvoice(), "application/pdf", "a.pdf"))
        .isInstanceOf(ConnectorException.class)
        .hasMessageContaining("401").hasMessageContaining("Incorrect API key")
        .extracting("errorCode").isEqualTo("OPENAI_ERROR");
    openai.fail(404, "The model `abc` does not exist or you do not have access to it.");
    assertThatThrownBy(() -> service.extract(request("pdfBox"), twoPageInvoice(), "application/pdf", "a.pdf"))
        .hasMessageContaining("`abc` does not exist");
  }

  @Test
  void anAnswerThatIsNotJsonIsAnError() throws Exception {
    openai.raw("Sure! The invoice number is INV-1.");
    assertThatThrownBy(() -> service.extract(request("pdfBox"), twoPageInvoice(), "application/pdf", "a.pdf"))
        .isInstanceOf(ConnectorException.class).extracting("errorCode").isEqualTo("MODEL_ANSWER_INVALID");
  }

  @Test
  void headersThatAreNotJsonAreRejectedWithoutEchoingThem() throws Exception {
    assertThatThrownBy(() -> service.extract(request("pdfBox", "Bearer sk-secret-in-wrong-format"), twoPageInvoice(), "application/pdf", "a.pdf"))
        .isInstanceOf(ConnectorException.class).extracting("errorCode").isEqualTo("HEADERS_INVALID");
    assertThatThrownBy(() -> service.extract(request("pdfBox", "Bearer sk-secret-in-wrong-format"), twoPageInvoice(), "application/pdf", "a.pdf"))
        .hasMessageNotContaining("sk-secret");
  }

  @Test
  void anUnreachableEndpointIsAClearError() throws Exception {
    var bad = new ExtractRequest(null, "pdfBox", "gpt-4.1", "http://127.0.0.1:1/v1", "{}", FIELDS);
    assertThatThrownBy(() -> service.extract(bad, twoPageInvoice(), "application/pdf", "a.pdf"))
        .isInstanceOf(ConnectorException.class).extracting("errorCode").isEqualTo("OPENAI_UNREACHABLE");
  }

  @Test
  void promptsListEveryFieldWithItsType() {
    String list = Prompts.fieldList(FIELDS);
    assertThat(list).contains("- invoiceNumber (STRING), required:", "- totalAmount (NUMBER), required:", "- poNumber (STRING): Purchase order");
  }
}
