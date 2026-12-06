package io.leo.idphub.idp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.leo.idphub.camunda.CamundaClient;
import io.leo.idphub.config.LeoProperties;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class IdpService {
  private static final Logger log = LoggerFactory.getLogger(IdpService.class);

  private final Repositories.Projects projects;
  private final Repositories.Documents documents;
  private final Repositories.TestCases testCases;
  private final Repositories.Runs runs;
  private final Repositories.Templates templates;
  private final Repositories.Deployments deployments;
  private final TemplateGenerator generator;
  private final CamundaClient camunda;
  private final LeoProperties props;
  private final ObjectMapper json;
  private final AtomicBoolean testProcessDeployed = new AtomicBoolean(false);

  public IdpService(Repositories.Projects projects, Repositories.Documents documents, Repositories.TestCases testCases,
      Repositories.Runs runs, Repositories.Templates templates, Repositories.Deployments deployments,
      TemplateGenerator generator, CamundaClient camunda, LeoProperties props, ObjectMapper json) {
    this.projects = projects;
    this.documents = documents;
    this.testCases = testCases;
    this.runs = runs;
    this.templates = templates;
    this.deployments = deployments;
    this.generator = generator;
    this.camunda = camunda;
    this.props = props;
    this.json = json;
  }

  // ---- projects & fields ---------------------------------------------------------------------

  public record FieldInput(String name, FieldType type, String prompt, boolean required) {}

  public record ProjectInput(String name, String description, String extractorType, String modelId, Double confidenceThreshold) {}

  public List<Project> listProjects() {
    return projects.findAllByOrderByUpdatedAtDesc();
  }

  public Project project(UUID id) {
    return projects.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "project not found"));
  }

  @Transactional
  public Project createProject(ProjectInput in, String user) {
    Project p = new Project();
    p.createdBy = user;
    apply(p, in);
    return projects.save(p);
  }

  @Transactional
  public Project updateProject(UUID id, ProjectInput in) {
    Project p = project(id);
    apply(p, in);
    p.updatedAt = Instant.now();
    return projects.save(p);
  }

  private void apply(Project p, ProjectInput in) {
    if (in.name() == null || in.name().isBlank()) throw bad("name is required");
    if (in.extractorType() != null && !props.idp().extractors().contains(in.extractorType())) throw bad("unknown extractor " + in.extractorType());
    if (in.modelId() != null && !props.idp().models().contains(in.modelId())) throw bad("unknown model " + in.modelId());
    p.name = in.name().strip();
    p.description = in.description();
    if (in.extractorType() != null) p.extractorType = in.extractorType();
    if (in.modelId() != null) p.modelId = in.modelId();
    if (in.confidenceThreshold() != null) {
      if (in.confidenceThreshold() <= 0 || in.confidenceThreshold() > 1) throw bad("confidence threshold must be in (0, 1]");
      p.confidenceThreshold = in.confidenceThreshold();
    }
  }

  @Transactional
  public void deleteProject(UUID id) {
    projects.delete(project(id));
  }

  /** Replaces the field list (the UI edits it as one form). */
  @Transactional
  public Project saveFields(UUID projectId, List<FieldInput> inputs) {
    Project p = project(projectId);
    Set<String> seen = new HashSet<>();
    for (FieldInput in : inputs) {
      if (in.name() == null || !TemplateGenerator.FIELD_NAME.matcher(in.name()).matches())
        throw bad("field name '" + in.name() + "' must be a FEEL-safe identifier (letters, digits, _; not starting with a digit)");
      if (!seen.add(in.name())) throw bad("duplicate field " + in.name());
      if (in.prompt() == null || in.prompt().isBlank()) throw bad("field " + in.name() + " needs a prompt");
    }
    p.fields.clear();
    projects.saveAndFlush(p); // unique (project, name): delete old rows before inserting renamed ones
    int pos = 0;
    for (FieldInput in : inputs) {
      Field f = new Field();
      f.project = p;
      f.position = pos++;
      f.name = in.name();
      f.type = in.type() == null ? FieldType.STRING : in.type();
      f.prompt = in.prompt().strip();
      f.required = in.required();
      p.fields.add(f);
    }
    p.updatedAt = Instant.now();
    return projects.save(p);
  }

  // ---- documents & test cases ----------------------------------------------------------------

  public List<StoredDocument> documents(UUID projectId) {
    project(projectId);
    return documents.findByProjectIdOrderByUploadedAtAsc(projectId);
  }

  public StoredDocument document(UUID id) {
    return documents.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "document not found"));
  }

  @Transactional
  public StoredDocument addDocument(UUID projectId, String fileName, String contentType, byte[] content, String user) {
    project(projectId);
    String type = contentType == null || contentType.isBlank() ? "application/pdf" : contentType;
    if (!type.equals("application/pdf") && !type.startsWith("image/")) throw bad("only PDF and images are supported, got " + type);
    StoredDocument d = new StoredDocument();
    d.projectId = projectId;
    d.fileName = fileName;
    d.contentType = type;
    d.sizeBytes = content.length;
    d.content = content;
    d.uploadedBy = user;
    return documents.save(d);
  }

  @Transactional
  public void deleteDocument(UUID id) {
    documents.delete(document(id));
  }

  public Map<String, Object> expected(UUID documentId) {
    return testCases.findById(documentId).map(tc -> readMap(tc.expectedJson)).orElse(null);
  }

  @Transactional
  public void saveTestCase(UUID documentId, Map<String, Object> expected, String user) {
    document(documentId);
    TestCase tc = testCases.findById(documentId).orElseGet(TestCase::new);
    tc.documentId = documentId;
    tc.expectedJson = write(expected);
    tc.updatedBy = user;
    tc.updatedAt = Instant.now();
    testCases.save(tc);
  }

  @Transactional
  public void deleteTestCase(UUID documentId) {
    testCases.deleteById(documentId);
  }

  // ---- extraction through the cluster --------------------------------------------------------

  /** Deploys the generic test process once per hub start (identical XML is not re-versioned). */
  void ensureTestProcess() {
    if (testProcessDeployed.get()) return;
    camunda.deploy(Map.of(TemplateGenerator.TEST_PROCESS_ID + ".bpmn", generator.testProcessXml().getBytes(StandardCharsets.UTF_8)));
    testProcessDeployed.set(true);
  }

  /**
   * Runs the project's current fields/model on one document through the cluster's IDP connector and
   * waits for the answer (awaitCompletion): no job worker of our own, no user token involved.
   * Not transactional on purpose: it waits on the cluster for up to the extraction timeout.
   */
  public ExtractionRun extract(UUID projectId, UUID documentId, String user) {
    Project p = project(projectId);
    if (p.fields.isEmpty()) throw bad("add at least one field first");
    StoredDocument d = document(documentId);
    if (!d.projectId.equals(projectId)) throw bad("document belongs to another project");
    ensureTestProcess();

    ExtractionRun run = new ExtractionRun();
    run.projectId = projectId;
    run.documentId = documentId;
    run.modelId = p.modelId;
    run.extractorType = p.extractorType;
    run.startedBy = user;
    long t0 = System.currentTimeMillis();
    try {
      JsonNode ref = camunda.uploadDocument(d.content, d.fileName, d.contentType);
      Map<String, Object> vars = new LinkedHashMap<>();
      vars.put("document", ref);
      vars.put("fields", json.readTree(generator.fieldsJson(p.fields)));
      vars.put("modelId", p.modelId);
      vars.put("extractorType", p.extractorType);
      JsonNode res = camunda.createInstance(TemplateGenerator.TEST_PROCESS_ID, vars, true,
          List.of("extractedFields", "fieldDetails", "extractionMetadata", "extractionError"));
      run.processInstanceKey = res.path("processInstanceKey").asText(null);
      JsonNode v = res.path("variables");
      if (v.hasNonNull("extractionError") || !v.hasNonNull("extractedFields")) {
        run.status = "FAILED";
        run.error = truncate(v.path("extractionError").asText("no result from the connector"), 2000);
      } else {
        run.status = "COMPLETED";
        run.rawJson = v.get("extractedFields").toString();
        ResultNormalizer.Normalized n = ResultNormalizer.normalize(p.fields, v.get("extractedFields"));
        ObjectNode out = json.createObjectNode();
        out.set("data", json.valueToTree(n.data()));
        out.set("missingRequired", json.valueToTree(n.missingRequired()));
        out.set("lowConfidence", json.valueToTree(ResultNormalizer.lowConfidence(p.fields, n.data(), v.get("fieldDetails"), p.confidenceThreshold)));
        run.normalizedJson = out.toString();
        if (v.hasNonNull("fieldDetails")) run.detailsJson = v.get("fieldDetails").toString();
        JsonNode meta = v.path("extractionMetadata");
        if (meta.has("tokenUsage")) run.totalTokens = meta.get("tokenUsage").asInt();
      }
    } catch (Exception e) {
      log.warn("extraction failed for project {} document {}", projectId, documentId, e);
      run.status = "FAILED";
      run.error = truncate(e.getMessage(), 2000);
    }
    run.latencyMs = System.currentTimeMillis() - t0;
    return runs.save(run);
  }

  public List<ExtractionRun> runs(UUID projectId) {
    return runs.findTop50ByProjectIdOrderByStartedAtDesc(projectId);
  }

  // ---- validation ----------------------------------------------------------------------------

  public record FieldCheck(String field, Object actual, Object expected, boolean passed) {}

  public record CaseResult(UUID documentId, String fileName, String status, String error, List<FieldCheck> checks) {}

  public record Validation(int documents, int fieldsChecked, int fieldsPassed, double accuracy, List<CaseResult> cases) {}

  /** Re-runs every document that has a test case with the current fields and model, field by field. */
  public Validation validate(UUID projectId, String user) {
    Project p = project(projectId);
    List<CaseResult> cases = new ArrayList<>();
    int checked = 0, passed = 0;
    for (StoredDocument d : documents(projectId)) {
      Map<String, Object> expected = expected(d.id);
      if (expected == null) continue;
      ExtractionRun run = extract(projectId, d.id, user);
      List<FieldCheck> checks = new ArrayList<>();
      Map<String, Object> actual = run.normalizedJson == null ? Map.of() : readMap(run.normalizedJson).get("data") instanceof Map<?, ?> m ? cast(m) : Map.of();
      for (Field f : p.fields) {
        if (!expected.containsKey(f.name)) continue;
        JsonNode exp = json.valueToTree(expected.get(f.name));
        Object act = ResultNormalizer.value(f.type, json.valueToTree(actual.get(f.name)));
        boolean ok = "COMPLETED".equals(run.status) && ResultNormalizer.matches(f.type, act, exp);
        checks.add(new FieldCheck(f.name, act, expected.get(f.name), ok));
        checked++;
        if (ok) passed++;
      }
      cases.add(new CaseResult(d.id, d.fileName, run.status, run.error, checks));
    }
    return new Validation(cases.size(), checked, passed, checked == 0 ? 0 : (double) passed / checked, cases);
  }

  // ---- publish & processes -------------------------------------------------------------------

  @Transactional
  public TemplateVersion publish(UUID projectId, Double accuracy, String user) {
    Project p = project(projectId);
    if (p.fields.isEmpty()) throw bad("add at least one field first");
    int next = templates.findFirstByProjectIdOrderByVersionDesc(projectId).map(t -> t.version + 1).orElse(1);
    TemplateVersion tv = new TemplateVersion();
    tv.projectId = projectId;
    tv.version = next;
    tv.templateId = generator.templateId(p);
    tv.templateJson = generator.elementTemplate(p, next);
    tv.modelId = p.modelId;
    tv.extractorType = p.extractorType;
    tv.accuracy = accuracy;
    tv.publishedBy = user;
    return templates.save(tv);
  }

  public List<TemplateVersion> versions(UUID projectId) {
    return templates.findByProjectIdOrderByVersionDesc(projectId);
  }

  public TemplateVersion version(UUID id) {
    return templates.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "template version not found"));
  }

  /**
   * Builds a new process from a published version (the version's own field snapshot lives in its
   * template JSON; the BPMN is generated from the project as it was published) and deploys it.
   */
  @Transactional
  public ProcessDeployment createProcess(UUID templateVersionId, String processId, String processName, String user) {
    TemplateVersion tv = version(templateVersionId);
    if (!tv.templateJson.contains(TemplateGenerator.CONNECTOR_TYPE))
      throw bad("version " + tv.version + " was published for the previous connector (io.camunda:idp-unstructured...): publish a new version to build a process from it");
    if (processId == null || !processId.matches("[A-Za-z_][A-Za-z0-9_.-]{0,100}")) throw bad("process id must be a valid BPMN id");
    Project snapshot = projectAsPublished(tv);
    String xml = generator.starterProcessXml(tv, snapshot, processId, processName == null || processName.isBlank() ? processId : processName);
    JsonNode res = camunda.deploy(Map.of(processId + ".bpmn", xml.getBytes(StandardCharsets.UTF_8)));
    JsonNode def = null;
    for (JsonNode d : res.path("deployments")) if (d.hasNonNull("processDefinition")) def = d.get("processDefinition");
    if (def == null) throw new IllegalStateException("deployment returned no process definition: " + res);
    ProcessDeployment pd = new ProcessDeployment();
    pd.templateVersionId = tv.id;
    pd.processId = processId;
    pd.processName = processName == null || processName.isBlank() ? processId : processName;
    pd.processDefinitionKey = def.path("processDefinitionKey").asText();
    pd.processVersion = def.path("processDefinitionVersion").asInt();
    pd.bpmnXml = xml;
    pd.deployedBy = user;
    return deployments.save(pd);
  }

  /** Rebuilds the project's fields, model, engine and threshold from the published template, so later edits don't leak in. */
  Project projectAsPublished(TemplateVersion tv) {
    Project live = project(tv.projectId);
    Project p = new Project();
    p.id = live.id;
    p.name = live.name;
    p.modelId = tv.modelId;
    p.extractorType = tv.extractorType;
    try {
      for (JsonNode prop : json.readTree(tv.templateJson).path("properties")) {
        String name = prop.path("binding").path("name").asText(prop.path("binding").path("key").asText());
        if (name.equals("fields")) {
          for (JsonNode item : json.readTree(prop.path("value").asText().substring(1))) {
            Field f = new Field();
            f.name = item.path("name").asText();
            f.type = FieldType.valueOf(item.path("type").asText("STRING"));
            f.prompt = item.path("prompt").asText();
            f.required = item.path("required").asBoolean();
            p.fields.add(f);
          }
        }
        if (name.equals("leoConfidenceThreshold")) p.confidenceThreshold = Double.parseDouble(prop.path("value").asText());
      }
      return p;
    } catch (Exception e) {
      throw new IllegalStateException("cannot read template version " + tv.id, e);
    }
  }

  public List<ProcessDeployment> processes(UUID projectId) {
    List<UUID> ids = versions(projectId).stream().map(t -> t.id).toList();
    return ids.isEmpty() ? List.of() : deployments.findByTemplateVersionIdInOrderByDeployedAtDesc(ids);
  }

  public ProcessDeployment processDeployment(UUID id) {
    return deployments.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "process not found"));
  }

  /** Starts the deployed process with an uploaded document, like any business system would. */
  public String startProcess(UUID deploymentId, String fileName, String contentType, byte[] content) {
    ProcessDeployment pd = processDeployment(deploymentId);
    JsonNode ref = camunda.uploadDocument(content, fileName, contentType == null ? "application/pdf" : contentType);
    JsonNode res = camunda.createInstance(pd.processId, Map.of("document", ref, "sourceFile", fileName), false, List.of());
    return res.path("processInstanceKey").asText();
  }

  /** State, current/finished elements, variables and incidents of one instance (from secondary storage). */
  public Map<String, Object> instance(String key) {
    Map<String, Object> out = new LinkedHashMap<>();
    JsonNode pi = camunda.search("/process-instances/search", Map.of("processInstanceKey", key)).path("items").path(0);
    out.put("state", pi.path("state").asText("UNKNOWN"));
    out.put("processDefinitionId", pi.path("processDefinitionId").asText(null));
    List<Map<String, String>> elements = new ArrayList<>();
    for (JsonNode e : camunda.search("/element-instances/search", Map.of("processInstanceKey", key)).path("items"))
      elements.add(Map.of("id", e.path("elementId").asText(), "name", e.path("elementName").asText(e.path("elementId").asText()),
          "state", e.path("state").asText(), "start", e.path("startDate").asText("")));
    elements.sort((a, b) -> a.get("start").compareTo(b.get("start")));
    out.put("elements", elements);
    Map<String, Object> vars = new LinkedHashMap<>();
    for (JsonNode v : camunda.search("/variables/search", Map.of("processInstanceKey", key, "scopeKey", key)).path("items")) {
      try {
        vars.put(v.path("name").asText(), json.readTree(v.path("value").asText()));
      } catch (Exception e) {
        vars.put(v.path("name").asText(), v.path("value").asText());
      }
    }
    out.put("variables", vars);
    List<String> incidents = new ArrayList<>();
    for (JsonNode i : camunda.search("/incidents/search", Map.of("processInstanceKey", key, "state", "ACTIVE")).path("items"))
      incidents.add(i.path("errorMessage").asText());
    out.put("incidents", incidents);
    out.put("operateUrl", camunda.operateUrl(key));
    return out;
  }

  // ---- helpers -------------------------------------------------------------------------------

  private Map<String, Object> readMap(String s) {
    try {
      return json.readValue(s, new TypeReference<LinkedHashMap<String, Object>>() {});
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> cast(Map<?, ?> m) {
    return (Map<String, Object>) m;
  }

  private String write(Object o) {
    try {
      return json.writeValueAsString(o);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static String truncate(String s, int n) {
    return s == null ? null : s.length() > n ? s.substring(0, n) : s;
  }

  private static ResponseStatusException bad(String msg) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
  }
}
