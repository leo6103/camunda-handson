package io.leo.idphub.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.leo.idphub.camunda.CamundaClient;
import io.leo.idphub.hub.HubClient;
import io.leo.idphub.idp.Repositories;
import io.leo.idphub.idp.TemplateGenerator;
import io.leo.idphub.idp.TemplateVersion;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The whole design-time loop over HTTP with a real database (H2) and a stubbed cluster:
 * project -> fields -> document -> extract -> test case -> validate -> publish -> new process.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApiIntegrationTest {

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @MockitoBean CamundaClient camunda;
  @MockitoBean HubClient hub;
  @Autowired Repositories.Templates templates;

  final JwtRequestPostProcessor demo = jwt().jwt(j -> j.claim("preferred_username", "demo").claim("azp", "leo-idp-hub"));

  @BeforeEach
  void cluster() throws Exception {
    when(camunda.uploadDocument(any(), anyString(), anyString())).thenReturn(json.readTree(
        "{\"camunda.document.type\":\"camunda\",\"storeId\":\"in-memory\",\"documentId\":\"d-1\",\"metadata\":{}}"));
    when(camunda.operateUrl(anyString())).thenAnswer(a -> "https://operate/processes/" + a.getArgument(0));
  }

  JsonNode body(org.springframework.test.web.servlet.ResultActions r) throws Exception {
    return json.readTree(r.andReturn().getResponse().getContentAsString());
  }

  @Test
  void apiNeedsALoginButConfigIsPublic() throws Exception {
    mvc.perform(get("/api/projects")).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/public/config")).andExpect(status().isOk())
        .andExpect(jsonPath("$.clientId").value("leo-idp-hub")).andExpect(jsonPath("$.realm").value("camunda-platform"));
    mvc.perform(get("/api/me").with(demo)).andExpect(jsonPath("$.username").value("demo"))
        .andExpect(jsonPath("$.models", hasItem("gpt-4.1")));
  }

  @Test
  void rejectsUnknownModelsAndUnsafeFieldNames() throws Exception {
    mvc.perform(post("/api/projects").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"x\",\"modelId\":\"claude-opus\"}")).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message", containsString("unknown model")));
    String id = body(mvc.perform(post("/api/projects").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"Names\"}"))).path("id").asText();
    mvc.perform(put("/api/projects/" + id + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fields\":[{\"name\":\"total amount\",\"type\":\"NUMBER\",\"prompt\":\"p\"}]}"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message", containsString("FEEL-safe")));
    mvc.perform(put("/api/projects/" + id + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fields\":[{\"name\":\"a\",\"prompt\":\"p\"},{\"name\":\"a\",\"prompt\":\"q\"}]}"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message", containsString("duplicate")));
  }

  @Test
  void aVersionPublishedForThePreviousConnectorCannotBuildAProcess() throws Exception {
    String pid = body(mvc.perform(post("/api/projects").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"Legacy\"}"))).path("id").asText();
    TemplateVersion old = new TemplateVersion();
    old.projectId = java.util.UUID.fromString(pid);
    old.version = 1;
    old.templateId = "leo-idp-legacy";
    old.templateJson = "{\"properties\":[{\"value\":\"io.camunda:idp-unstructured-connector-template:1\"}]}";
    old.modelId = "gpt-4.1";
    old.extractorType = "pdfBox";
    templates.save(old);
    mvc.perform(post("/api/versions/" + old.id + "/processes").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"processId\":\"legacy-intake\"}")).andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message", containsString("previous connector")));
    mvc.perform(get("/api/versions/" + old.id + "/template").with(demo)).andExpect(status().isOk());
    verify(camunda, never()).deploy(argThat(m -> m.containsKey("legacy-intake.bpmn")));
  }

  @Test
  void theReviewThresholdIsValidatedAndStored() throws Exception {
    String id = body(mvc.perform(post("/api/projects").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"T\"}"))).path("id").asText();
    mvc.perform(get("/api/projects/" + id).with(demo)).andExpect(jsonPath("$.confidenceThreshold").value(0.9));
    for (String bad : new String[] {"0", "1.5", "-0.1"})
      mvc.perform(put("/api/projects/" + id).with(demo).contentType(MediaType.APPLICATION_JSON)
          .content("{\"name\":\"T\",\"confidenceThreshold\":" + bad + "}")).andExpect(status().isBadRequest());
    mvc.perform(put("/api/projects/" + id).with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"T\",\"confidenceThreshold\":0.75}")).andExpect(jsonPath("$.confidenceThreshold").value(0.75));
  }

  @Test
  void publishingGoesStraightIntoCamundaHubAndAHubOutageNeverUndoesIt() throws Exception {
    when(hub.enabled()).thenReturn(true);
    when(hub.workspace(any())).thenReturn(json.readTree("{\"workspaceKey\":\"ws-1\",\"name\":\"Order Operations\"}"));
    when(hub.ensureProject(eq("ws-1"), anyString())).thenReturn(json.readTree("{\"projectKey\":\"hp-1\"}"));
    when(hub.createFile(eq("hp-1"), anyString(), anyString())).thenReturn(json.readTree("{\"fileKey\":\"hf-1\",\"revision\":1}"));
    when(hub.file("hf-1")).thenReturn(json.readTree("{\"fileKey\":\"hf-1\",\"revision\":4}"));
    when(hub.createVersion(eq("hf-1"), eq("v1"), anyString(), eq(true))).thenReturn(json.readTree("{\"versionKey\":\"hv-1\"}"));
    when(hub.createVersion(eq("hf-1"), eq("v2"), anyString(), eq(true)))
        .thenThrow(new IllegalStateException("hub is down")).thenReturn(json.readTree("{\"versionKey\":\"hv-2\"}"));

    String pid = body(mvc.perform(post("/api/projects").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"Debug\"}"))).path("id").asText();
    mvc.perform(put("/api/projects/" + pid + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fields\":[{\"name\":\"total\",\"type\":\"NUMBER\",\"prompt\":\"Total\"}]}")).andExpect(status().isOk());

    // v1: creates project + file in Hub, then a Hub version shared with the organization
    JsonNode v1 = body(mvc.perform(post("/api/projects/" + pid + "/versions").with(demo)).andExpect(status().isCreated()));
    assertThat(v1.path("hubVersionKey").asText()).isEqualTo("hv-1");
    assertThat(v1.path("hubSyncedAt").isNull()).isFalse();
    verify(hub).createFile(eq("hp-1"), eq("Debug.json"), contains("leo-idp-debug-"));

    // v2: the file already exists (revision 4 is read first), content is updated, but Hub is down
    JsonNode v2 = body(mvc.perform(post("/api/projects/" + pid + "/versions").with(demo)).andExpect(status().isCreated()));
    verify(hub).updateFile(eq("hf-1"), anyString(), eq(4));
    assertThat(v2.path("hubVersionKey").isNull()).isTrue();
    assertThat(v2.path("hubError").asText()).contains("hub is down");
    verify(hub, times(1)).createFile(anyString(), anyString(), anyString()); // still one file per project

    // retry from the UI once Hub is back
    mvc.perform(post("/api/versions/" + v2.path("id").asText() + "/hub").with(demo)).andExpect(status().isOk())
        .andExpect(jsonPath("$.hubVersionKey").value("hv-2")).andExpect(jsonPath("$.hubError").doesNotExist());

    // Hub deleted the file meanwhile: it is created again
    when(hub.file("hf-1")).thenReturn(null);
    when(hub.createFile(eq("hp-1"), anyString(), anyString())).thenReturn(json.readTree("{\"fileKey\":\"hf-2\"}"));
    when(hub.createVersion(eq("hf-2"), eq("v3"), anyString(), eq(true))).thenReturn(json.readTree("{\"versionKey\":\"hv-3\"}"));
    mvc.perform(post("/api/projects/" + pid + "/versions").with(demo)).andExpect(jsonPath("$.hubVersionKey").value("hv-3"))
        .andExpect(jsonPath("$.hubScope").value("ORGANIZATION"));

    // "Publish to workspace": a version of the Hub file that is not shared with the organization
    when(hub.file("hf-2")).thenReturn(json.readTree("{\"fileKey\":\"hf-2\",\"revision\":2}"));
    when(hub.createVersion(eq("hf-2"), eq("v4"), anyString(), eq(false))).thenReturn(json.readTree("{\"versionKey\":\"hv-4\"}"));
    mvc.perform(post("/api/projects/" + pid + "/versions").with(demo).contentType(MediaType.APPLICATION_JSON).content("{\"scope\":\"workspace\"}"))
        .andExpect(jsonPath("$.hubVersionKey").value("hv-4")).andExpect(jsonPath("$.hubScope").value("WORKSPACE"));
    verify(hub).createVersion(eq("hf-2"), eq("v4"), anyString(), eq(false));
    mvc.perform(post("/api/projects/" + pid + "/versions").with(demo).contentType(MediaType.APPLICATION_JSON).content("{\"scope\":\"everyone\"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void withoutHubCredentialsPublishingStaysLocalAndSyncIsRefused() throws Exception {
    when(hub.enabled()).thenReturn(false);
    String pid = body(mvc.perform(post("/api/projects").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"Local\"}"))).path("id").asText();
    mvc.perform(put("/api/projects/" + pid + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fields\":[{\"name\":\"a\",\"prompt\":\"p\"}]}")).andExpect(status().isOk());
    JsonNode v = body(mvc.perform(post("/api/projects/" + pid + "/versions").with(demo)).andExpect(status().isCreated()));
    assertThat(v.path("hubVersionKey").isNull()).isTrue();
    verify(hub, never()).createVersion(any(), any(), any(), anyBoolean());
    mvc.perform(post("/api/versions/" + v.path("id").asText() + "/hub").with(demo)).andExpect(status().isConflict());
    mvc.perform(get("/api/hub").with(demo)).andExpect(jsonPath("$.enabled").value(false));
  }

  @Test
  @SuppressWarnings("unchecked")
  void designTestPublishAndUseInANewProcess() throws Exception {
    // 1. project + typed fields
    JsonNode p = body(mvc.perform(post("/api/projects").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"Invoice header\",\"description\":\"d\",\"modelId\":\"gpt-4.1-mini\",\"extractorType\":\"pdfBox\"}"))
        .andExpect(status().isCreated()));
    String pid = p.path("id").asText();
    assertThat(p.path("createdBy").asText()).isEqualTo("demo");
    mvc.perform(put("/api/projects/" + pid + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON).content("""
        {"fields":[{"name":"invoiceNumber","type":"STRING","prompt":"Invoice No.","required":true},
                   {"name":"totalAmount","type":"NUMBER","prompt":"Grand total","required":true},
                   {"name":"dueDate","type":"DATE","prompt":"Due date","required":false}]}"""))
        .andExpect(status().isOk()).andExpect(jsonPath("$.fields", hasSize(3)))
        .andExpect(jsonPath("$.fields[1].type").value("NUMBER"));

    // 2. document
    byte[] pdf = "%PDF-1.4 fake".getBytes(StandardCharsets.UTF_8);
    String did = body(mvc.perform(multipart("/api/projects/" + pid + "/documents")
        .file(new MockMultipartFile("file", "acme.pdf", "application/pdf", pdf)).with(demo))
        .andExpect(status().isCreated())).path("id").asText();
    mvc.perform(get("/api/documents/" + did + "/content").with(demo))
        .andExpect(status().isOk()).andExpect(content().bytes(pdf)).andExpect(content().contentType("application/pdf"));
    mvc.perform(multipart("/api/projects/" + pid + "/documents")
        .file(new MockMultipartFile("file", "a.docx", "application/msword", pdf)).with(demo))
        .andExpect(status().isBadRequest());

    // 3. extract through the (stubbed) cluster: messy answer, typed by the hub
    when(camunda.createInstance(eq(TemplateGenerator.TEST_PROCESS_ID), anyMap(), eq(true), anyList())).thenReturn(json.readTree("""
        {"processInstanceKey":"2251799813000001","variables":{
          "extractedFields":{"invoiceNumber":" INV-2026-0412 ","totalAmount":"12,480.00 USD","dueDate":"next month"},
          "fieldDetails":{
            "invoiceNumber":{"value":" INV-2026-0412 ","page":1,"quote":"Invoice No.: INV-2026-0412","grounded":true,"confidence":0.99},
            "totalAmount":{"value":"12,480.00 USD","page":2,"quote":"TOTAL 12,480.00","grounded":true,"confidence":0.62},
            "dueDate":{"value":"next month","page":1,"quote":"payable next month","grounded":false,"confidence":0.97}},
          "extractionMetadata":{"tokenUsage":512}}}"""));
    JsonNode run = body(mvc.perform(post("/api/projects/" + pid + "/documents/" + did + "/extract").with(demo)).andExpect(status().isOk()));
    assertThat(run.path("status").asText()).isEqualTo("COMPLETED");
    assertThat(run.path("normalized").path("data").path("invoiceNumber").asText()).isEqualTo("INV-2026-0412");
    assertThat(run.path("normalized").path("data").path("totalAmount").decimalValue()).isEqualByComparingTo("12480");
    assertThat(run.path("normalized").path("data").path("dueDate").isNull()).isTrue();
    assertThat(run.path("totalTokens").asInt()).isEqualTo(512);
    // evidence and the review rule: unsure total (0.62 < 0.9), ungrounded date; the invoice number is fine
    assertThat(run.path("details").path("invoiceNumber").path("quote").asText()).isEqualTo("Invoice No.: INV-2026-0412");
    assertThat(run.path("normalized").path("lowConfidence")).extracting(JsonNode::asText).containsExactly("totalAmount");
    assertThat(run.path("normalized").path("data").path("dueDate").isNull()).as("a value that does not type is null, so it needs no review").isTrue();
    assertThat(run.path("operateUrl").asText()).endsWith("2251799813000001");

    ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
    verify(camunda).createInstance(eq(TemplateGenerator.TEST_PROCESS_ID), vars.capture(), eq(true), anyList());
    assertThat(vars.getValue()).containsEntry("modelId", "gpt-4.1-mini").containsEntry("extractorType", "pdfBox").containsKey("document");
    assertThat(vars.getValue().get("fields").toString()).contains("Grand total").contains("\"type\":\"NUMBER\"").contains("\"required\":true");
    // (the test process is deployed once per hub start, so whether this test is the one that triggers it depends on test order)

    // 4. test case + validate: two of three fields match
    mvc.perform(put("/api/documents/" + did + "/test-case").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"invoiceNumber\":\"inv-2026-0412\",\"totalAmount\":\"12480\",\"dueDate\":\"2026-12-28\"}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.expected.totalAmount").value("12480"));
    JsonNode v = body(mvc.perform(post("/api/projects/" + pid + "/validate").with(demo)).andExpect(status().isOk()));
    assertThat(v.path("documents").asInt()).isEqualTo(1);
    assertThat(v.path("fieldsChecked").asInt()).isEqualTo(3);
    assertThat(v.path("fieldsPassed").asInt()).isEqualTo(2);
    assertThat(v.path("cases").path(0).path("checks").path(2).path("passed").asBoolean()).isFalse();

    // a failing connector shows up as a FAILED run, not as a 500
    when(camunda.createInstance(eq(TemplateGenerator.TEST_PROCESS_ID), anyMap(), eq(true), anyList())).thenReturn(json.readTree(
        "{\"processInstanceKey\":\"2251799813000002\",\"variables\":{\"extractionError\":\"The model `abc` does not exist\"}}"));
    mvc.perform(post("/api/projects/" + pid + "/documents/" + did + "/extract").with(demo))
        .andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.error", containsString("abc")));
    mvc.perform(get("/api/projects/" + pid + "/runs").with(demo)).andExpect(jsonPath("$", hasSize(3)));

    // 5. publish twice: versions 1 and 2, template downloadable
    String v1 = body(mvc.perform(post("/api/projects/" + pid + "/versions").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"accuracy\":0.67}")).andExpect(status().isCreated()).andExpect(jsonPath("$.version").value(1))).path("id").asText();
    mvc.perform(post("/api/projects/" + pid + "/versions").with(demo)).andExpect(jsonPath("$.version").value(2));
    JsonNode tpl = body(mvc.perform(get("/api/versions/" + v1 + "/template").with(demo)).andExpect(status().isOk())
        .andExpect(header().string("Content-Disposition", containsString("-v1.json"))));
    assertThat(tpl.path("version").asInt()).isEqualTo(1);
    assertThat(tpl.path("id").asText()).startsWith("leo-idp-invoice-header-");

    // 6. new process from version 1, deployed to the (stubbed) cluster
    when(camunda.deploy(argThat(m -> m.containsKey("invoice-intake.bpmn")))).thenReturn(json.readTree(
        "{\"deployments\":[{\"processDefinition\":{\"processDefinitionKey\":\"2251799813009999\",\"processDefinitionVersion\":1}}]}"));
    JsonNode proc = body(mvc.perform(post("/api/versions/" + v1 + "/processes").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"processId\":\"invoice-intake\",\"processName\":\"Invoice intake\"}")).andExpect(status().isCreated()));
    assertThat(proc.path("processDefinitionKey").asText()).isEqualTo("2251799813009999");
    String bpmn = mvc.perform(get("/api/processes/" + proc.path("id").asText() + "/bpmn").with(demo))
        .andReturn().getResponse().getContentAsString();
    assertThat(bpmn).contains("zeebe:modelerTemplate=\"" + tpl.path("id").asText() + "\"").contains("zeebe:modelerTemplateVersion=\"1\"");
    mvc.perform(get("/api/projects/" + pid + "/processes").with(demo)).andExpect(jsonPath("$", hasSize(1)));
    mvc.perform(post("/api/versions/" + v1 + "/processes").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"processId\":\"1 bad id\"}")).andExpect(status().isBadRequest());

    // 7. start it with a document
    when(camunda.createInstance(eq("invoice-intake"), anyMap(), eq(false), anyList()))
        .thenReturn(json.readTree("{\"processInstanceKey\":\"2251799813012345\"}"));
    mvc.perform(multipart("/api/processes/" + proc.path("id").asText() + "/instances")
        .file(new MockMultipartFile("file", "acme.pdf", "application/pdf", pdf)).with(demo))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.processInstanceKey").value("2251799813012345"));

    // cascade delete
    mvc.perform(delete("/api/projects/" + pid).with(demo)).andExpect(status().isNoContent());
    mvc.perform(get("/api/projects/" + pid).with(demo)).andExpect(status().isNotFound());
  }


  // ---- rules, review and model comparison -----------------------------------------------------

  String project(String name) throws Exception {
    return body(mvc.perform(post("/api/projects").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"" + name + "\"}"))).path("id").asText();
  }

  String document(String pid, String fileName) throws Exception {
    return body(mvc.perform(multipart("/api/projects/" + pid + "/documents")
        .file(new MockMultipartFile("file", fileName, "application/pdf", "%PDF-1.4 fake".getBytes(StandardCharsets.UTF_8))).with(demo))
        .andExpect(status().isCreated())).path("id").asText();
  }

  /** What the stubbed cluster answers: one document with the given raw fields and per-field details. */
  void clusterAnswers(String extractedFields, String fieldDetails) throws Exception {
    when(camunda.createInstance(eq(TemplateGenerator.TEST_PROCESS_ID), anyMap(), eq(true), anyList())).thenReturn(json.readTree(
        "{\"processInstanceKey\":\"2251799813000009\",\"variables\":{\"extractedFields\":" + extractedFields
            + ",\"fieldDetails\":" + fieldDetails + ",\"extractionMetadata\":{\"tokenUsage\":100,\"latencyMs\":777}}}"));
  }

  static final String SURE = "{\"page\":1,\"quote\":\"q\",\"grounded\":true,\"confidence\":0.99}";

  @Test
  @SuppressWarnings("unchecked")
  void fieldRulesAreCheckedStoredAndSentToTheConnector() throws Exception {
    String pid = project("Rules");
    mvc.perform(put("/api/projects/" + pid + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fields\":[{\"name\":\"ref\",\"type\":\"STRING\",\"prompt\":\"p\",\"pattern\":\"[A-\"}]}"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message", containsString("regular expression")));
    mvc.perform(put("/api/projects/" + pid + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fields\":[{\"name\":\"total\",\"type\":\"NUMBER\",\"prompt\":\"p\",\"allowedValues\":[\"1\"]}]}"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message", containsString("only apply to string")));

    mvc.perform(put("/api/projects/" + pid + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON).content("""
        {"fields":[{"name":"ref","type":"STRING","prompt":"Reference","required":true,"pattern":"^INV-[0-9]+$"},
                   {"name":"status","type":"STRING","prompt":"Payment status","allowedValues":[" Paid ","paid","Unpaid",""]},
                   {"name":"note","type":"STRING","prompt":"Free text"}]}"""))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.fields[0].pattern").value("^INV-[0-9]+$"))
        .andExpect(jsonPath("$.fields[1].allowedValues", contains("Paid", "Unpaid")))
        .andExpect(jsonPath("$.fields[2].allowedValues", hasSize(0)));

    String did = document(pid, "a.pdf");
    clusterAnswers("{\"ref\":\"X-1\",\"status\":\"Maybe\",\"note\":\"hi\"}",
        "{\"ref\":" + SURE + ",\"status\":" + SURE + ",\"note\":" + SURE + "}");
    JsonNode run = body(mvc.perform(post("/api/projects/" + pid + "/documents/" + did + "/extract").with(demo)).andExpect(status().isOk()));
    JsonNode n = run.path("normalized");
    // the broken values are kept so a reviewer sees what the model said
    assertThat(n.path("data").path("ref").asText()).isEqualTo("X-1");
    assertThat(n.path("invalid")).extracting(JsonNode::asText).containsExactly("ref", "status");
    assertThat(n.path("needsReview").asBoolean()).isTrue();
    assertThat(n.path("validation").path("ref").path("status").asText()).isEqualTo("REVIEW");
    assertThat(n.path("validation").path("ref").path("reasons")).extracting(JsonNode::asText).containsExactly("PATTERN_MISMATCH");
    assertThat(n.path("validation").path("status").path("reasons")).extracting(JsonNode::asText).containsExactly("NOT_ALLOWED_VALUE");
    assertThat(n.path("validation").path("note").path("status").asText()).isEqualTo("OK");

    ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
    verify(camunda).createInstance(eq(TemplateGenerator.TEST_PROCESS_ID), vars.capture(), eq(true), anyList());
    assertThat(vars.getValue().get("fields").toString()).contains("^INV-[0-9]+$").contains("Paid").contains("Unpaid");

    // the published version carries the rules and the process built from it routes invalid values to a person
    String vid = body(mvc.perform(post("/api/projects/" + pid + "/versions").with(demo)).andExpect(status().isCreated())).path("id").asText();
    assertThat(mvc.perform(get("/api/versions/" + vid + "/template").with(demo)).andReturn().getResponse().getContentAsString())
        .contains("allowedValues").contains("extractionInvalidFields");
    when(camunda.deploy(argThat(m -> m.containsKey("rules-intake.bpmn")))).thenReturn(json.readTree(
        "{\"deployments\":[{\"processDefinition\":{\"processDefinitionKey\":\"2251799813009998\",\"processDefinitionVersion\":1}}]}"));
    String procId = body(mvc.perform(post("/api/versions/" + vid + "/processes").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"processId\":\"rules-intake\"}")).andExpect(status().isCreated())).path("id").asText();
    assertThat(mvc.perform(get("/api/processes/" + procId + "/bpmn").with(demo)).andReturn().getResponse().getContentAsString())
        .contains("count(extractionInvalidFields) = 0").contains("INV-[0-9]+");
  }

  @Test
  void aPersonsCorrectionsBecomeTheTestCase() throws Exception {
    String pid = project("Review");
    mvc.perform(put("/api/projects/" + pid + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fields\":[{\"name\":\"fullName\",\"prompt\":\"p\",\"required\":true},{\"name\":\"email\",\"prompt\":\"e\"}]}"))
        .andExpect(status().isOk());
    String did = document(pid, "cv.pdf");
    mvc.perform(get("/api/projects/" + pid + "/review").with(demo)).andExpect(jsonPath("$", hasSize(0)));

    // the model is unsure about the name: it lands in the queue
    clusterAnswers("{\"fullName\":\"Leo\",\"email\":\"a@b.c\"}",
        "{\"fullName\":" + SURE.replace("0.99", "0.5") + ",\"email\":" + SURE + "}");
    JsonNode run = body(mvc.perform(post("/api/projects/" + pid + "/documents/" + did + "/extract").with(demo)));
    JsonNode queue = body(mvc.perform(get("/api/projects/" + pid + "/review").with(demo)).andExpect(jsonPath("$", hasSize(1))));
    assertThat(queue.get(0).path("id").asText()).isEqualTo(run.path("id").asText());
    assertThat(queue.get(0).path("normalized").path("validation").path("fullName").path("reasons").get(0).asText()).isEqualTo("LOW_CONFIDENCE");
    assertThat(run.path("latencyMs").asLong()).isEqualTo(777); // the connector's extraction time, not the hub's round trip

    // a test-case run on the same document does not enter the queue or hide the real one
    mvc.perform(put("/api/documents/" + did + "/test-case").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fullName\":\"x\"}")).andExpect(status().isOk());
    mvc.perform(post("/api/projects/" + pid + "/validate").with(demo)).andExpect(status().isOk());
    mvc.perform(get("/api/projects/" + pid + "/review").with(demo)).andExpect(jsonPath("$", hasSize(1)))
        .andExpect(jsonPath("$[0].id").value(run.path("id").asText()));

    // the reviewer fixes the name, blanks the email and keeps the result as a test case
    JsonNode reviewed = body(mvc.perform(post("/api/runs/" + run.path("id").asText() + "/review").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"values\":{\"fullName\":\"Phan Khoi Nguyen\",\"email\":\"  \"},\"saveAsTestCase\":true}")).andExpect(status().isOk()));
    assertThat(reviewed.path("reviewedBy").asText()).isEqualTo("demo");
    assertThat(reviewed.path("corrections").path("fullName").asText()).isEqualTo("Phan Khoi Nguyen");
    assertThat(reviewed.path("corrections").path("email").isNull()).isTrue();
    mvc.perform(get("/api/projects/" + pid + "/review").with(demo)).andExpect(jsonPath("$", hasSize(0)));
    mvc.perform(get("/api/projects/" + pid + "/documents").with(demo))
        .andExpect(jsonPath("$[0].expected.fullName").value("Phan Khoi Nguyen"))
        .andExpect(jsonPath("$[0].expected.email").value(nullValue()));

    // without saving as a test case the previous expected values stay
    clusterAnswers("{\"fullName\":\"Leo\"}", "{\"fullName\":" + SURE.replace("0.99", "0.5") + "}");
    String second = body(mvc.perform(post("/api/projects/" + pid + "/documents/" + did + "/extract").with(demo))).path("id").asText();
    mvc.perform(get("/api/projects/" + pid + "/review").with(demo)).andExpect(jsonPath("$", hasSize(1)));
    mvc.perform(post("/api/runs/" + second + "/review").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"values\":{\"fullName\":\"Someone Else\"},\"saveAsTestCase\":false}")).andExpect(status().isOk());
    mvc.perform(get("/api/projects/" + pid + "/documents").with(demo)).andExpect(jsonPath("$[0].expected.fullName").value("Phan Khoi Nguyen"));
    mvc.perform(post("/api/runs/" + java.util.UUID.randomUUID() + "/review").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"values\":{}}")).andExpect(status().isNotFound());
  }

  @Test
  @SuppressWarnings("unchecked")
  void theSameTestCasesRunWithEachModelSideBySide() throws Exception {
    String pid = project("Compare");
    mvc.perform(put("/api/projects/" + pid + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fields\":[{\"name\":\"fullName\",\"prompt\":\"p\"},{\"name\":\"email\",\"prompt\":\"e\"}]}")).andExpect(status().isOk());
    String did = document(pid, "cv.pdf");
    mvc.perform(put("/api/documents/" + did + "/test-case").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fullName\":\"Phan Khoi Nguyen\",\"email\":\"a@b.c\"}")).andExpect(status().isOk());

    // the bigger model gets both right; the mini one gets the name wrong
    java.util.List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
    when(camunda.createInstance(eq(TemplateGenerator.TEST_PROCESS_ID), anyMap(), eq(true), anyList())).thenAnswer(a -> {
      String model = String.valueOf(((Map<String, Object>) a.getArgument(1)).get("modelId"));
      asked.add(model);
      String name = model.equals("gpt-4.1") ? "Phan Khoi Nguyen" : "Leo";
      return json.readTree("{\"processInstanceKey\":\"22517998130001\",\"variables\":{\"extractedFields\":{\"fullName\":\"" + name
          + "\",\"email\":\"a@b.c\"},\"fieldDetails\":{},\"extractionMetadata\":{\"tokenUsage\":" + (model.equals("gpt-4.1") ? 900 : 300) + "}}}");
    });

    JsonNode both = body(mvc.perform(post("/api/projects/" + pid + "/compare").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"models\":[\"gpt-4.1\",\"gpt-4.1-mini\",\"gpt-4.1\"]}")).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2))));
    assertThat(asked).containsExactly("gpt-4.1", "gpt-4.1-mini");
    assertThat(both.get(0).path("modelId").asText()).isEqualTo("gpt-4.1");
    assertThat(both.get(0).path("accuracy").asDouble()).isEqualTo(1.0);
    assertThat(both.get(0).path("totalTokens").asInt()).isEqualTo(900);
    assertThat(both.get(1).path("modelId").asText()).isEqualTo("gpt-4.1-mini");
    assertThat(both.get(1).path("fieldsPassed").asInt()).isEqualTo(1);
    assertThat(both.get(1).path("accuracy").asDouble()).isEqualTo(0.5);
    assertThat(both.get(1).path("fields").get(0).path("field").asText()).isEqualTo("fullName");
    assertThat(both.get(1).path("fields").get(0).path("passed").asInt()).isZero();
    assertThat(both.get(1).path("fields").get(1).path("passed").asInt()).isEqualTo(1);

    // each run is kept with the model it used, marked as a comparison run
    JsonNode runs = body(mvc.perform(get("/api/projects/" + pid + "/runs").with(demo)));
    assertThat(runs).extracting(r -> r.path("modelId").asText() + ":" + r.path("kind").asText())
        .containsExactlyInAnyOrder("gpt-4.1:COMPARE", "gpt-4.1-mini:COMPARE");

    mvc.perform(post("/api/projects/" + pid + "/compare").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"models\":[\"gpt-4.1\"]}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message", containsString("at least two")));
    mvc.perform(post("/api/projects/" + pid + "/compare").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"models\":[\"gpt-4.1\",\"claude-opus\"]}")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.message", containsString("unknown model")));
  }

  @Test
  @SuppressWarnings("unchecked")
  void theLastValidationAndComparisonSurviveAReload() throws Exception {
    String pid = project("Saved results");
    mvc.perform(get("/api/projects/" + pid + "/validation").with(demo))
        .andExpect(jsonPath("$.validation").value(nullValue())).andExpect(jsonPath("$.comparison", hasSize(0)));
    mvc.perform(put("/api/projects/" + pid + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fields\":[{\"name\":\"fullName\",\"prompt\":\"p\"}]}")).andExpect(status().isOk());
    String did = document(pid, "cv.pdf");
    mvc.perform(put("/api/documents/" + did + "/test-case").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fullName\":\"Leo\"}")).andExpect(status().isOk());
    clusterAnswers("{\"fullName\":\"Leo\"}", "{}");
    mvc.perform(post("/api/projects/" + pid + "/validate").with(demo)).andExpect(status().isOk());
    mvc.perform(post("/api/projects/" + pid + "/compare").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"models\":[\"gpt-4.1\",\"gpt-4.1-mini\"]}")).andExpect(status().isOk());
    // a later validation replaces the earlier one
    clusterAnswers("{\"fullName\":\"Someone\"}", "{}");
    mvc.perform(post("/api/projects/" + pid + "/validate").with(demo)).andExpect(status().isOk());

    mvc.perform(get("/api/projects/" + pid + "/validation").with(demo))
        .andExpect(jsonPath("$.validation.accuracy").value(0.0))
        .andExpect(jsonPath("$.validation.cases[0].fileName").value("cv.pdf"))
        .andExpect(jsonPath("$.comparison", hasSize(2)))
        .andExpect(jsonPath("$.comparison[1].modelId").value("gpt-4.1-mini"))
        .andExpect(jsonPath("$.comparison[0].accuracy").value(1.0));
  }

  @Test
  @SuppressWarnings("unchecked")
  void anInstanceOfAGeneratedProcessEntersTheReviewQueueAndIsCompletedByTheReview() throws Exception {
    String pid = project("Process review");
    mvc.perform(put("/api/projects/" + pid + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fields\":[{\"name\":\"fullName\",\"prompt\":\"p\",\"required\":true}]}")).andExpect(status().isOk());
    String version = body(mvc.perform(post("/api/projects/" + pid + "/versions").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{}")).andExpect(status().isCreated())).path("id").asText();
    when(camunda.deploy(argThat(m -> m.containsKey("pr-intake.bpmn")))).thenReturn(json.readTree(
        "{\"deployments\":[{\"processDefinition\":{\"processDefinitionKey\":\"2251799813000777\",\"processDefinitionVersion\":1}}]}"));
    String dep = body(mvc.perform(post("/api/versions/" + version + "/processes").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"processId\":\"pr-intake\"}")).andExpect(status().isCreated())).path("id").asText();
    when(camunda.createInstance(eq("pr-intake"), anyMap(), eq(false), anyList()))
        .thenReturn(json.readTree("{\"processInstanceKey\":\"2251799813555\"}"));
    mvc.perform(multipart("/api/processes/" + dep + "/instances")
        .file(new MockMultipartFile("file", "scan.pdf", "application/pdf", "%PDF-1.4 x".getBytes(StandardCharsets.UTF_8))).with(demo))
        .andExpect(status().isCreated());

    // still running: nothing to review, the sample documents stay clean of it
    when(camunda.search(eq("/process-instances/search"), anyMap())).thenReturn(json.readTree("{\"items\":[{\"state\":\"ACTIVE\"}]}"));
    when(camunda.search(eq("/element-instances/search"), anyMap())).thenReturn(json.readTree("{\"items\":[]}"));
    when(camunda.search(eq("/incidents/search"), anyMap())).thenReturn(json.readTree("{\"items\":[]}"));
    when(camunda.search(eq("/variables/search"), anyMap())).thenReturn(json.readTree("{\"items\":[]}"));
    mvc.perform(get("/api/projects/" + pid + "/review").with(demo)).andExpect(jsonPath("$", hasSize(0)));
    mvc.perform(get("/api/projects/" + pid + "/documents").with(demo)).andExpect(jsonPath("$", hasSize(0)));

    // the connector finished; the quote is not in the document, so the process waits in "Review extraction"
    when(camunda.search(eq("/variables/search"), anyMap())).thenReturn(json.readTree("""
        {"items":[
          {"name":"extractedData","value":"{\\"fullName\\":\\"Leo\\"}"},
          {"name":"extractionDetails","value":"{\\"fullName\\":{\\"page\\":1,\\"quote\\":\\"q\\",\\"grounded\\":false,\\"confidence\\":0.99}}"},
          {"name":"extractionMetadata","value":"{\\"tokenUsage\\":42,\\"latencyMs\\":1234}"},
          {"name":"extractionLowConfidenceFields","value":"[\\"fullName\\"]"}]}"""));
    JsonNode queue = body(mvc.perform(get("/api/projects/" + pid + "/review").with(demo)).andExpect(jsonPath("$", hasSize(1))));
    JsonNode run = queue.get(0);
    assertThat(run.path("kind").asText()).isEqualTo("PROCESS");
    assertThat(run.path("documentName").asText()).isEqualTo("scan.pdf"); // not in the sample list, still named
    assertThat(run.path("processInstanceKey").asText()).isEqualTo("2251799813555");
    assertThat(run.path("totalTokens").asInt()).isEqualTo(42);
    assertThat(run.path("latencyMs").asLong()).isEqualTo(1234); // the connector's measure, not the time until the hub looked
    assertThat(run.path("normalized").path("data").path("fullName").asText()).isEqualTo("Leo");
    assertThat(run.path("normalized").path("validation").path("fullName").path("reasons").get(0).asText()).isEqualTo("QUOTE_NOT_FOUND");
    mvc.perform(get("/api/documents/" + run.path("documentId").asText() + "/content").with(demo)).andExpect(status().isOk());

    // reviewing hands the values back to the waiting user task
    when(camunda.search(eq("/user-tasks/search"), anyMap())).thenReturn(json.readTree("{\"items\":[{\"userTaskKey\":\"77\"}]}"));
    mvc.perform(post("/api/runs/" + run.path("id").asText() + "/review").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"values\":{\"fullName\":\"Phan Khoi Nguyen\"},\"saveAsTestCase\":false}")).andExpect(status().isOk());
    verify(camunda).completeReviewTask(eq("2251799813555"), argThat(v -> v.containsKey("reviewedData")));
    mvc.perform(get("/api/projects/" + pid + "/review").with(demo)).andExpect(jsonPath("$", hasSize(0)));
  }

  @Autowired io.leo.idphub.idp.StpMetrics stp;
  @Autowired io.micrometer.core.instrument.MeterRegistry registry;

  @Test
  void templatesNameThemselvesToTheConnectorAndStpComesFromTheEngine() throws Exception {
    String pid = project("Metrics");
    mvc.perform(put("/api/projects/" + pid + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fields\":[{\"name\":\"fullName\",\"prompt\":\"p\",\"required\":true}]}")).andExpect(status().isOk());
    JsonNode v = body(mvc.perform(post("/api/projects/" + pid + "/versions").with(demo)).andExpect(status().isCreated()));
    String tpl = mvc.perform(get("/api/versions/" + v.path("id").asText() + "/template").with(demo)).andReturn().getResponse().getContentAsString();
    JsonNode props = json.readTree(tpl).path("properties");
    java.util.Map<String, String> headers = new java.util.HashMap<>();
    for (JsonNode pr : props) if ("zeebe:taskHeader".equals(pr.path("binding").path("type").asText())) headers.put(pr.path("binding").path("key").asText(), pr.path("value").asText());
    assertThat(headers).containsEntry("leoTemplateId", v.path("templateId").asText()).containsEntry("leoTemplateVersion", "1");

    when(camunda.deploy(argThat(m -> m.containsKey("metrics-intake.bpmn")))).thenReturn(json.readTree(
        "{\"deployments\":[{\"processDefinition\":{\"processDefinitionKey\":\"2251799813000888\",\"processDefinitionVersion\":1}}]}"));
    String dep = body(mvc.perform(post("/api/versions/" + v.path("id").asText() + "/processes").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"processId\":\"metrics-intake\"}"))).path("id").asText();
    String bpmn = mvc.perform(get("/api/processes/" + dep + "/bpmn").with(demo)).andReturn().getResponse().getContentAsString();
    assertThat(bpmn).contains("key=\"leoTemplateId\" value=\"" + v.path("templateId").asText() + "\"").contains("key=\"leoTemplateVersion\" value=\"1\"");

    // the hub's own test runs tell the connector which template they design (labelled source=design there)
    clusterAnswers("{\"fullName\":\"Leo\"}", "{}");
    String did = document(pid, "cv.pdf");
    mvc.perform(post("/api/projects/" + pid + "/documents/" + did + "/extract").with(demo)).andExpect(status().isOk());
    verify(camunda, atLeastOnce()).createInstance(eq(TemplateGenerator.TEST_PROCESS_ID),
        argThat(m -> v.path("templateId").asText().equals(m.get("leoTemplateId"))), eq(true), anyList());

    // 7 documents: 4 straight through, 3 to review (1 of them a failed extraction), 1 still extracting
    when(camunda.elementStatistics(anyString())).thenReturn(json.readTree("""
        {"items":[{"elementId":"Task_Extract","active":1,"completed":6,"canceled":0,"incidents":0},
                  {"elementId":"End_Extracted","active":0,"completed":4,"canceled":0,"incidents":0},
                  {"elementId":"Boundary_Failed","active":0,"completed":1,"canceled":0,"incidents":0},
                  {"elementId":"Task_Review","active":2,"completed":1,"canceled":0,"incidents":0}]}"""));
    stp.refresh();
    java.util.function.Function<String, Double> g = route -> registry.get("leo.idp.process.documents")
        .tags("template_id", v.path("templateId").asText(), "process_id", "metrics-intake", "route", route).gauge().value();
    assertThat(g.apply("straight_through")).isEqualTo(4.0);
    assertThat(g.apply("review")).isEqualTo(3.0);
    assertThat(g.apply("extraction_failed")).isEqualTo(1.0);
    assertThat(g.apply("in_flight")).isEqualTo(1.0);
  }

  @Test
  void aFailedExtractionWaitsForAPersonWhoTypesTheValues() throws Exception {
    String pid = project("Failed review");
    mvc.perform(put("/api/projects/" + pid + "/fields").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"fields\":[{\"name\":\"invoiceNumber\",\"prompt\":\"p\",\"required\":true}]}")).andExpect(status().isOk());
    String did = document(pid, "scan.pdf");
    when(camunda.createInstance(eq(TemplateGenerator.TEST_PROCESS_ID), anyMap(), eq(true), anyList())).thenReturn(json.readTree(
        "{\"processInstanceKey\":\"2251799813000077\",\"variables\":{\"extractionError\":\"The PDF has no text layer (a scan?)\",\"extractionErrorCode\":\"NO_TEXT_LAYER\"}}"));
    JsonNode run = body(mvc.perform(post("/api/projects/" + pid + "/documents/" + did + "/extract").with(demo)));
    assertThat(run.path("status").asText()).isEqualTo("FAILED");

    // the failure is in the queue with its reason
    JsonNode queue = body(mvc.perform(get("/api/projects/" + pid + "/review").with(demo)).andExpect(jsonPath("$", hasSize(1))));
    assertThat(queue.get(0).path("id").asText()).isEqualTo(run.path("id").asText());
    assertThat(queue.get(0).path("error").asText()).contains("no text layer");
    assertThat(queue.get(0).path("documentName").asText()).isEqualTo("scan.pdf");
    assertThat(queue.get(0).path("errorCode").asText()).isEqualTo("NO_TEXT_LAYER"); // the screen tells a scan from a damaged file

    // the reviewer reads the scan and types the value, which becomes the document's test case
    mvc.perform(post("/api/runs/" + run.path("id").asText() + "/review").with(demo).contentType(MediaType.APPLICATION_JSON)
        .content("{\"values\":{\"invoiceNumber\":\"INV-1001\"},\"saveAsTestCase\":true}")).andExpect(status().isOk())
        .andExpect(jsonPath("$.corrections.invoiceNumber").value("INV-1001"));
    mvc.perform(get("/api/projects/" + pid + "/review").with(demo)).andExpect(jsonPath("$", hasSize(0)));
    mvc.perform(get("/api/projects/" + pid + "/documents").with(demo)).andExpect(jsonPath("$[0].expected.invoiceNumber").value("INV-1001"));
  }

  @Test
  void aReadOnlyGuestCanLookButNotChangeOrRun() throws Exception {
    String pid = project("Guest view");
    JwtRequestPostProcessor guest = jwt().jwt(j -> j.claim("preferred_username", "guest").claim("azp", "leo-idp-hub")
        .claim("realm_access", Map.of("roles", java.util.List.of("leo-idp-hub-readonly", "offline_access"))));
    mvc.perform(get("/api/me").with(guest)).andExpect(jsonPath("$.readOnly").value(true));
    mvc.perform(get("/api/me").with(demo)).andExpect(jsonPath("$.readOnly").value(false));
    mvc.perform(get("/api/projects/" + pid).with(guest)).andExpect(status().isOk());
    mvc.perform(get("/api/projects/" + pid + "/review").with(guest)).andExpect(status().isOk());
    mvc.perform(post("/api/projects").with(guest).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
        .andExpect(status().isForbidden()).andExpect(jsonPath("$.message", containsString("read-only")));
    mvc.perform(post("/api/projects/" + pid + "/validate").with(guest)).andExpect(status().isForbidden());
    mvc.perform(delete("/api/projects/" + pid).with(guest)).andExpect(status().isForbidden());
    mvc.perform(get("/api/projects/" + pid).with(demo)).andExpect(status().isOk()); // still there
  }
}
