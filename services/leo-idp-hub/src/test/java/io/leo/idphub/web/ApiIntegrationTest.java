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
    mvc.perform(post("/api/projects/" + pid + "/versions").with(demo)).andExpect(jsonPath("$.hubVersionKey").value("hv-3"));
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
    verify(camunda).deploy(argThat(m -> m.containsKey(TemplateGenerator.TEST_PROCESS_ID + ".bpmn")));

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

}
