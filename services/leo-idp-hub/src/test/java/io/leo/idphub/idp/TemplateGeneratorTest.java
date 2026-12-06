package io.leo.idphub.idp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

class TemplateGeneratorTest {

  final ObjectMapper json = new ObjectMapper();
  final TemplateGenerator gen = new TemplateGenerator(json);

  Map<String, JsonNode> byBinding(JsonNode template) {
    Map<String, JsonNode> out = new HashMap<>();
    for (JsonNode p : template.path("properties")) {
      JsonNode b = p.path("binding");
      out.put(b.path("type").asText() + ":" + b.path("name").asText(b.path("key").asText(b.path("property").asText())), p);
    }
    return out;
  }

  @Test
  void elementTemplateUsesTheClusterConnectorAndHubSecrets() throws Exception {
    Project p = Fixtures.invoiceProject();
    JsonNode t = json.readTree(gen.elementTemplate(p, 3));
    assertThat(t.path("id").asText()).isEqualTo("leo-idp-supplier-invoices-test-0f1e2d3c");
    assertThat(t.path("version").asInt()).isEqualTo(3);
    assertThat(t.path("elementType").path("value").asText()).isEqualTo("bpmn:ServiceTask");
    Map<String, JsonNode> props = byBinding(t);
        assertThat(props.get("zeebe:taskDefinition:type").path("value").asText()).isEqualTo("leo:idp-extract:1");
    assertThat(props.get("zeebe:input:endpoint").path("value").asText()).isEqualTo("{{secrets.IDP_OPENAI_COMPATIBLE_ENDPOINT}}");
    assertThat(props.get("zeebe:input:headers").path("value").asText()).isEqualTo("{{secrets.IDP_OPENAI_COMPATIBLE_HEADERS}}");
    assertThat(props.get("zeebe:input:extractor").path("value").asText()).isEqualTo("pdfBox");
    assertThat(props.get("zeebe:input:model").path("value").asText()).isEqualTo("gpt-4.1");
    assertThat(props.get("zeebe:input:document").path("value").asText()).isEqualTo("=document");
    assertThat(props.get("zeebe:input:fields").path("value").asText()).startsWith("=[{\"name\":\"invoiceNumber\",\"type\":\"STRING\"");
    assertThat(props.get("zeebe:taskHeader:leoConfidenceThreshold").path("value").asText()).isEqualTo("0.9");
    assertThat(props.get("zeebe:taskHeader:resultExpression").path("value").asText()).startsWith("={")
        .contains("extractionMissingFields", "extractionLowConfidenceFields", "extractionInvalidFields", "d.confidence < 0.9");
    assertThat(props.get("zeebe:taskHeader:errorExpression").path("value").asText()).contains("EXTRACTION_FAILED");
    // every property is bound and every non-hidden one sits in a declared group
    for (JsonNode prop : t.path("properties")) {
      assertThat(prop.path("binding").path("type").asText()).isNotEmpty();
      if (!prop.path("type").asText().equals("Hidden")) assertThat(prop.path("group").asText()).isIn("input", "output", "error", "retries");
    }
  }

  Document parse(String xml) throws Exception {
    DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
    f.setNamespaceAware(true);
    return f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void starterProcessAppliesTheTemplateWithTheSameValues() throws Exception {
    Project p = Fixtures.invoiceProject();
    TemplateVersion tv = new TemplateVersion();
    tv.templateId = gen.templateId(p);
    tv.version = 2;
    String xml = gen.starterProcessXml(tv, p, "invoice-intake", "Invoice intake & <review>");
    Document doc = parse(xml);
    String Z = "http://camunda.org/schema/zeebe/1.0", B = "http://www.omg.org/spec/BPMN/20100524/MODEL";
    Element process = (Element) doc.getElementsByTagNameNS(B, "process").item(0);
    assertThat(process.getAttribute("id")).isEqualTo("invoice-intake");
    assertThat(process.getAttribute("name")).isEqualTo("Invoice intake & <review>");
    Element task = (Element) doc.getElementsByTagNameNS(B, "serviceTask").item(0);
    assertThat(task.getAttributeNS(Z, "modelerTemplate")).isEqualTo(tv.templateId);
    assertThat(task.getAttributeNS(Z, "modelerTemplateVersion")).isEqualTo("2");

    Map<String, String> inputs = new HashMap<>();
    NodeList in = doc.getElementsByTagNameNS(Z, "input");
    for (int i = 0; i < in.getLength(); i++) inputs.put(((Element) in.item(i)).getAttribute("target"), ((Element) in.item(i)).getAttribute("source"));
    Map<String, String> headers = new HashMap<>();
    NodeList hs = doc.getElementsByTagNameNS(Z, "header");
    for (int i = 0; i < hs.getLength(); i++) headers.put(((Element) hs.item(i)).getAttribute("key"), ((Element) hs.item(i)).getAttribute("value"));

    // the BPMN carries exactly what the template would set (XML escaping round-trips)
    Map<String, JsonNode> props = byBinding(json.readTree(gen.elementTemplate(p, 2)));
    assertThat(inputs.get("fields")).isEqualTo(props.get("zeebe:input:fields").path("value").asText());
    assertThat(inputs.get("model")).isEqualTo("gpt-4.1");
    assertThat(headers.get("leoConfidenceThreshold")).isEqualTo("0.9");
    assertThat(headers.get("resultExpression")).isEqualTo(props.get("zeebe:taskHeader:resultExpression").path("value").asText());
    assertThat(headers.get("errorExpression")).isEqualTo(props.get("zeebe:taskHeader:errorExpression").path("value").asText());
    assertThat(inputs).containsEntry("headers", TemplateGenerator.SECRET_HEADERS).containsEntry("endpoint", TemplateGenerator.SECRET_ENDPOINT)
        .containsEntry("document", "=document");
    assertThat(doc.getElementsByTagNameNS(B, "serviceTask").item(0).getAttributes().getNamedItem("zeebe:modelerTemplate")).isNotNull();
    assertThat(task.getElementsByTagNameNS(Z, "taskDefinition").item(0).getAttributes().getNamedItem("type").getNodeValue()).isEqualTo("leo:idp-extract:1");
    assertThat(xml).contains("count(extractionLowConfidenceFields) = 0").contains("count(extractionInvalidFields) = 0");
  }

  @Test
  void testProcessIsWellFormed() throws Exception {
    Document doc = parse(gen.testProcessXml());
    assertThat(doc.getElementsByTagNameNS("http://www.omg.org/spec/BPMN/20100524/MODEL", "process").item(0)
        .getAttributes().getNamedItem("id").getNodeValue()).isEqualTo(TemplateGenerator.TEST_PROCESS_ID);
  }

  @Test
  void publishedVersionRebuildsTheProjectAsItWasPublished() {
    Project live = Fixtures.invoiceProject();
    TemplateVersion tv = new TemplateVersion();
    tv.projectId = live.id;
    tv.version = 1;
    tv.templateId = gen.templateId(live);
    tv.templateJson = gen.elementTemplate(live, 1);
    tv.modelId = live.modelId;
    tv.extractorType = live.extractorType;

    Repositories.Projects repo = mock(Repositories.Projects.class);
    when(repo.findById(live.id)).thenReturn(Optional.of(live));
    IdpService svc = new IdpService(repo, null, null, null, null, null, null, gen, null, null, json);

    // later edits to the live project must not change what the version deploys
    live.fields.get(0).prompt = "changed after publishing";
    live.fields.remove(3);
    live.confidenceThreshold = 0.5;

    Project snap = svc.projectAsPublished(tv);
    assertThat(snap.fields).extracting(f -> f.name).containsExactly("invoiceNumber", "totalAmount", "invoiceDate", "vatIncluded");
    assertThat(snap.fields).extracting(f -> f.type).containsExactly(FieldType.STRING, FieldType.NUMBER, FieldType.DATE, FieldType.BOOLEAN);
    assertThat(snap.fields).extracting(f -> f.required).containsExactly(true, true, false, false);
    assertThat(snap.fields.get(0).prompt).isEqualTo("The invoiceNumber of the invoice.");
    assertThat(snap.confidenceThreshold).isEqualTo(0.9);
    assertThat(gen.resultExpression(snap.fields, snap.confidenceThreshold)).isEqualTo(gen.resultExpression(Fixtures.invoiceProject().fields, 0.9));
  }

  @Test
  void rulesTravelWithTheTemplateAndComeBackInTheSnapshot() throws Exception {
    Project live = Fixtures.ruledProject();
    // fields without rules keep the exact JSON they had before rules existed
    assertThat(gen.fieldsJson(Fixtures.invoiceProject().fields)).doesNotContain("pattern").doesNotContain("allowedValues");
    JsonNode items = json.readTree(gen.fieldsJson(live.fields));
    assertThat(items.get(0).path("pattern").asText()).isEqualTo("^INV-[0-9]+$");
    assertThat(items.get(1).path("allowedValues")).extracting(JsonNode::asText).containsExactly("Paid", "Unpaid");
    assertThat(items.get(2).has("pattern")).isFalse();

    TemplateVersion tv = new TemplateVersion();
    tv.projectId = live.id;
    tv.version = 1;
    tv.templateId = gen.templateId(live);
    tv.templateJson = gen.elementTemplate(live, 1);
    tv.modelId = live.modelId;
    tv.extractorType = live.extractorType;
    Repositories.Projects repo = mock(Repositories.Projects.class);
    when(repo.findById(live.id)).thenReturn(Optional.of(live));
    IdpService svc = new IdpService(repo, null, null, null, null, null, null, gen, null, null, json);
    live.fields.get(0).pattern = "changed after publishing";
    live.fields.get(1).allowedValues = null;

    Project snap = svc.projectAsPublished(tv);
    assertThat(snap.fields.get(0).pattern).isEqualTo("^INV-[0-9]+$");
    assertThat(snap.fields.get(1).allowed()).containsExactly("Paid", "Unpaid");
    assertThat(gen.resultExpression(snap.fields, 0.9)).isEqualTo(gen.resultExpression(Fixtures.ruledProject().fields, 0.9));
  }

  @Test
  void matchingTypesExpectedValuesTheSameWay() throws Exception {
    assertThat(ResultNormalizer.matches(FieldType.NUMBER, new java.math.BigDecimal("12480.00"), json.readTree("\"12,480\""))).isTrue();
    assertThat(ResultNormalizer.matches(FieldType.STRING, "INV-1", json.readTree("\"inv-1\""))).isTrue();
    assertThat(ResultNormalizer.matches(FieldType.BOOLEAN, true, json.readTree("\"yes\""))).isTrue();
    assertThat(ResultNormalizer.matches(FieldType.DATE, "2026-11-30", json.readTree("\"2026-11-29\""))).isFalse();
    assertThat(ResultNormalizer.matches(FieldType.STRING, null, json.readTree("null"))).isTrue();
    assertThat(ResultNormalizer.matches(FieldType.STRING, null, json.readTree("\"x\""))).isFalse();
  }

  @Test
  void theMinimalProcessHasOneTaskThreeEndsAndAPlaceToExtend() throws Exception {
    Project p = Fixtures.invoiceProject();
    TemplateVersion tv = new TemplateVersion();
    tv.templateId = gen.templateId(p);
    tv.version = 1;
    String B = "http://www.omg.org/spec/BPMN/20100524/MODEL";
    Document doc = parse(gen.starterProcessXml(tv, p, "invoice-intake", "Invoice intake", TemplateGenerator.Layout.MINIMAL));
    assertThat(doc.getElementsByTagNameNS(B, "serviceTask").getLength()).isEqualTo(1);
    assertThat(doc.getElementsByTagNameNS(B, "userTask").getLength()).isZero();
    java.util.List<String> ends = new java.util.ArrayList<>();
    NodeList e = doc.getElementsByTagNameNS(B, "endEvent");
    for (int i = 0; i < e.getLength(); i++) ends.add(((Element) e.item(i)).getAttribute("id"));
    assertThat(ends).containsExactlyInAnyOrder("End_Extracted", "End_NeedsCheck", "End_Failed");
    // the gateway's "yes" flow is the extension point: it goes straight to End_Extracted, the docs say so
    Element complete = null;
    NodeList flows = doc.getElementsByTagNameNS(B, "sequenceFlow");
    for (int i = 0; i < flows.getLength(); i++) if (((Element) flows.item(i)).getAttribute("id").equals("F_Complete")) complete = (Element) flows.item(i);
    assertThat(complete.getAttribute("targetRef")).isEqualTo("End_Extracted");
    assertThat(doc.getElementsByTagNameNS(B, "documentation").item(0).getTextContent()).contains("F_Complete").contains("extractedData");
    // every element in the diagram
    assertThat(doc.getElementsByTagNameNS("http://www.omg.org/spec/BPMN/20100524/DI", "BPMNShape").getLength()).isEqualTo(7);
  }

  @Test
  void stpCountsTheMinimalEndsAsNotStraightThrough() throws Exception {
    Map<String, Long> r = StpMetrics.routes(json.readTree("""
        {"items":[{"elementId":"End_Extracted","completed":5},{"elementId":"End_NeedsCheck","completed":2},
                  {"elementId":"End_Failed","completed":1},{"elementId":"Boundary_Failed","completed":1},{"elementId":"Task_Extract","active":1}]}"""));
    assertThat(r).containsEntry("straight_through", 5L).containsEntry("review", 3L).containsEntry("extraction_failed", 1L).containsEntry("in_flight", 1L);
  }
}
