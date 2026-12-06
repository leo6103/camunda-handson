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
  private final Repositories.Validations validations;
  private final Repositories.Templates templates;
  private final Repositories.Deployments deployments;
  private final TemplateGenerator generator;
  private final CamundaClient camunda;
  private final LeoProperties props;
  private final ObjectMapper json;
  private final AtomicBoolean testProcessDeployed = new AtomicBoolean(false);

  public IdpService(Repositories.Projects projects, Repositories.Documents documents, Repositories.TestCases testCases,
      Repositories.Runs runs, Repositories.Validations validations, Repositories.Templates templates, Repositories.Deployments deployments,
      TemplateGenerator generator, CamundaClient camunda, LeoProperties props, ObjectMapper json) {
    this.projects = projects;
    this.documents = documents;
    this.testCases = testCases;
    this.runs = runs;
    this.validations = validations;
    this.templates = templates;
    this.deployments = deployments;
    this.generator = generator;
    this.camunda = camunda;
    this.props = props;
    this.json = json;
  }

  // ---- projects & fields ---------------------------------------------------------------------

  public record FieldInput(String name, FieldType type, String prompt, boolean required, String pattern, List<String> allowedValues) {}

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
      boolean ruled = (in.pattern() != null && !in.pattern().isBlank()) || !cleanAllowed(in.allowedValues()).isEmpty();
      if (ruled && in.type() != null && in.type() != FieldType.STRING)
        throw bad("field " + in.name() + ": a pattern or allowed values only apply to string fields (the type already limits " + in.type().name().toLowerCase() + ")");
      if (in.pattern() != null && !in.pattern().isBlank()) {
        if (in.pattern().length() > 300) throw bad("field " + in.name() + ": the pattern is longer than 300 characters");
        try {
          java.util.regex.Pattern.compile(in.pattern());
        } catch (java.util.regex.PatternSyntaxException e) {
          throw bad("field " + in.name() + ": the pattern is not a valid regular expression (" + e.getDescription() + ")");
        }
      }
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
      f.pattern = in.pattern() == null || in.pattern().isBlank() ? null : in.pattern();
      List<String> allowed = cleanAllowed(in.allowedValues());
      f.allowedValues = allowed.isEmpty() ? null : write(allowed);
      p.fields.add(f);
    }
    p.updatedAt = Instant.now();
    return projects.save(p);
  }

  /** Trimmed, no blanks, no duplicates (ignoring case): the list the rules are checked against. */
  static List<String> cleanAllowed(List<String> in) {
    if (in == null) return List.of();
    List<String> out = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (String a : in) {
      if (a == null || a.isBlank()) continue;
      if (seen.add(a.strip().toLowerCase(java.util.Locale.ROOT))) out.add(a.strip());
    }
    return out;
  }

  // ---- documents & test cases ----------------------------------------------------------------

  public List<StoredDocument> documents(UUID projectId) {
    project(projectId);
    return documents.findByProjectIdAndSourceOrderByUploadedAtAsc(projectId, "SAMPLE");
  }

  /** File names of documents by id, also of the ones sent through a process (not in the sample list). */
  public Map<UUID, String> fileNames(java.util.Collection<UUID> ids) {
    Map<UUID, String> out = new java.util.HashMap<>();
    if (ids.isEmpty()) return out;
    for (Object[] row : documents.fileNames(ids)) out.put((UUID) row[0], (String) row[1]);
    return out;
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
    return extract(projectId, documentId, user, null, "EXTRACT");
  }

  /** As above, with another model than the project's (model comparison) and the kind of run it is recorded as. */
  public ExtractionRun extract(UUID projectId, UUID documentId, String user, String modelOverride, String kind) {
    Project p = project(projectId);
    String model = modelOverride == null ? p.modelId : modelOverride;
    if (!props.idp().models().contains(model)) throw bad("unknown model " + model);
    if (p.fields.isEmpty()) throw bad("add at least one field first");
    StoredDocument d = document(documentId);
    if (!d.projectId.equals(projectId)) throw bad("document belongs to another project");
    ensureTestProcess();

    ExtractionRun run = new ExtractionRun();
    run.projectId = projectId;
    run.documentId = documentId;
    run.modelId = model;
    run.extractorType = p.extractorType;
    run.kind = kind;
    run.startedBy = user;
    long t0 = System.currentTimeMillis();
    try {
      JsonNode ref = camunda.uploadDocument(d.content, d.fileName, d.contentType);
      Map<String, Object> vars = new LinkedHashMap<>();
      vars.put("document", ref);
      vars.put("fields", json.readTree(generator.fieldsJson(p.fields)));
      vars.put("modelId", model);
      vars.put("extractorType", p.extractorType);
      vars.put("leoTemplateId", generator.templateId(p)); // the connector labels its metrics with it (source=design)
      JsonNode res = camunda.createInstance(TemplateGenerator.TEST_PROCESS_ID, vars, true,
          List.of("extractedFields", "fieldDetails", "extractionMetadata", "extractionError", "extractionErrorCode"));
      run.processInstanceKey = res.path("processInstanceKey").asText(null);
      JsonNode v = res.path("variables");
      if (v.hasNonNull("extractionError") || !v.hasNonNull("extractedFields")) {
        run.status = "FAILED";
        run.error = truncate(v.path("extractionError").asText("no result from the connector"), 2000);
        run.errorCode = v.hasNonNull("extractionErrorCode") ? v.get("extractionErrorCode").asText() : null;
      } else {
        run.status = "COMPLETED";
        run.rawJson = v.get("extractedFields").toString();
        ResultNormalizer.Normalized n = ResultNormalizer.normalize(p.fields, v.get("extractedFields"));
        ObjectNode out = json.createObjectNode();
        out.set("data", json.valueToTree(n.data()));
        out.set("missingRequired", json.valueToTree(n.missingRequired()));
        out.set("lowConfidence", json.valueToTree(ResultNormalizer.lowConfidence(p.fields, n.data(), v.get("fieldDetails"), p.confidenceThreshold)));
        out.set("invalid", json.valueToTree(ResultNormalizer.invalid(p.fields, n.data())));
        Map<String, ResultNormalizer.FieldValidation> verdict = ResultNormalizer.validation(p.fields, n.data(), v.get("fieldDetails"), p.confidenceThreshold);
        out.set("validation", json.valueToTree(verdict));
        out.put("needsReview", ResultNormalizer.needsReview(verdict));
        run.normalizedJson = out.toString();
        if (v.hasNonNull("fieldDetails")) run.detailsJson = v.get("fieldDetails").toString();
        JsonNode meta = v.path("extractionMetadata");
        if (meta.has("tokenUsage")) run.totalTokens = meta.get("tokenUsage").asInt();
        // the connector's own measure of the extraction, like runs of real processes (not upload + engine + wait)
        if (meta.path("latencyMs").isNumber()) run.latencyMs = meta.get("latencyMs").asLong();
      }
    } catch (Exception e) {
      log.warn("extraction failed for project {} document {}", projectId, documentId, e);
      run.status = "FAILED";
      run.error = truncate(e.getMessage(), 2000);
    }
    // a failed run has no extraction time from the connector: keep the hub's time until the error
    if (run.latencyMs == null) run.latencyMs = System.currentTimeMillis() - t0;
    return runs.save(run);
  }

  public List<ExtractionRun> runs(UUID projectId) {
    return runs.findTop50ByProjectIdOrderByStartedAtDesc(projectId);
  }

  // ---- validation ----------------------------------------------------------------------------

  public record FieldCheck(String field, Object actual, Object expected, boolean passed) {}

  public record CaseResult(UUID documentId, String fileName, String status, String error, List<FieldCheck> checks) {}

  /** How one field did over all test cases. */
  public record FieldScore(String field, int checked, int passed) {}

  /**
   * The result of running every test case with one model. {@code modelId} is the model used, totals are over the
   * runs of this validation only.
   */
  public record Validation(int documents, int fieldsChecked, int fieldsPassed, double accuracy, List<CaseResult> cases,
      String modelId, int totalTokens, double averageLatencyMs, int failedRuns, List<FieldScore> fields) {}

  /** Re-runs every document that has a test case with the current fields and model, field by field. */
  public Validation validate(UUID projectId, String user) {
    Validation v = runValidation(projectId, user, null, "VALIDATE");
    saveValidation(projectId, "VALIDATE", v, user);
    return v;
  }

  /** The last validation of the project, or null when none was run yet. */
  public Validation lastValidation(UUID projectId) {
    return lastSaved(projectId, "VALIDATE", new TypeReference<Validation>() {});
  }

  /** The last model comparison of the project (empty when none was run yet). */
  public List<Validation> lastComparison(UUID projectId) {
    List<Validation> l = lastSaved(projectId, "COMPARE", new TypeReference<List<Validation>>() {});
    return l == null ? List.of() : l;
  }

  private <T> T lastSaved(UUID projectId, String kind, TypeReference<T> type) {
    project(projectId);
    return validations.findFirstByProjectIdAndKindOrderByCreatedAtDesc(projectId, kind).map(sv -> {
      try {
        return json.readValue(sv.resultJson, type);
      } catch (Exception e) {
        log.warn("cannot read saved {} of project {}", kind, projectId, e);
        return (T) null;
      }
    }).orElse(null);
  }

  private void saveValidation(UUID projectId, String kind, Object result, String user) {
    SavedValidation sv = new SavedValidation();
    sv.projectId = projectId;
    sv.kind = kind;
    sv.resultJson = write(result);
    sv.createdBy = user;
    validations.save(sv);
  }

  /** The same with another model; {@code kind} says where the runs are recorded from (VALIDATE or COMPARE). */
  private Validation runValidation(UUID projectId, String user, String modelOverride, String kind) {
    Project p = project(projectId);
    String model = modelOverride == null ? p.modelId : modelOverride;
    List<CaseResult> cases = new ArrayList<>();
    Map<String, int[]> perField = new LinkedHashMap<>();
    for (Field f : p.fields) perField.put(f.name, new int[2]);
    int checked = 0, passed = 0, tokens = 0, failed = 0;
    long latency = 0;
    for (StoredDocument d : documents(projectId)) {
      Map<String, Object> expected = expected(d.id);
      if (expected == null) continue;
      ExtractionRun run = extract(projectId, d.id, user, model, kind);
      if (run.totalTokens != null) tokens += run.totalTokens;
      if (run.latencyMs != null) latency += run.latencyMs;
      if (!"COMPLETED".equals(run.status)) failed++;
      List<FieldCheck> checks = new ArrayList<>();
      Map<String, Object> actual = run.normalizedJson == null ? Map.of() : readMap(run.normalizedJson).get("data") instanceof Map<?, ?> m ? cast(m) : Map.of();
      for (Field f : p.fields) {
        if (!expected.containsKey(f.name)) continue;
        JsonNode exp = json.valueToTree(expected.get(f.name));
        Object act = ResultNormalizer.value(f.type, json.valueToTree(actual.get(f.name)));
        boolean ok = "COMPLETED".equals(run.status) && ResultNormalizer.matches(f.type, act, exp);
        checks.add(new FieldCheck(f.name, act, expected.get(f.name), ok));
        checked++;
        perField.get(f.name)[0]++;
        if (ok) {
          passed++;
          perField.get(f.name)[1]++;
        }
      }
      cases.add(new CaseResult(d.id, d.fileName, run.status, run.error, checks));
    }
    List<FieldScore> fieldScores = perField.entrySet().stream().map(e -> new FieldScore(e.getKey(), e.getValue()[0], e.getValue()[1])).toList();
    return new Validation(cases.size(), checked, passed, checked == 0 ? 0 : (double) passed / checked, cases,
        model, tokens, cases.isEmpty() ? 0 : (double) latency / cases.size(), failed, fieldScores);
  }

  /** The same test cases run with each model, side by side. A model is run once even if listed twice. */
  public List<Validation> compare(UUID projectId, List<String> models, String user) {
    if (models == null || models.size() < 2) throw bad("pick at least two models to compare");
    if (models.size() > 4) throw bad("compare at most four models at a time");
    for (String m : models) if (!props.idp().models().contains(m)) throw bad("unknown model " + m);
    List<Validation> out = new ArrayList<>();
    for (String m : models.stream().distinct().toList()) out.add(runValidation(projectId, user, m, "COMPARE"));
    saveValidation(projectId, "COMPARE", out, user);
    return out;
  }

  // ---- review --------------------------------------------------------------------------------

  /**
   * What a person still has to look at: for each document the latest extraction made in the hub (not the test-case
   * and comparison runs) that nobody has reviewed yet, if it finished with a flagged field or failed altogether
   * (unreadable PDF, scan for the text engine, model error): then the reviewer types every value from the document.
   */
  public List<ExtractionRun> reviewQueue(UUID projectId) {
    project(projectId);
    refreshProcessRuns(projectId);
    Map<UUID, ExtractionRun> latest = new LinkedHashMap<>();
    for (ExtractionRun r : runs.findByProjectIdAndKindInOrderByStartedAtDesc(projectId, List.of("EXTRACT", "PROCESS"))) latest.putIfAbsent(r.documentId, r);
    return latest.values().stream()
        .filter(r -> r.reviewedAt == null && ("FAILED".equals(r.status) || "COMPLETED".equals(r.status) && needsReview(r)))
        .toList();
  }

  static boolean needsReview(ExtractionRun r) {
    try {
      return r.normalizedJson != null && new ObjectMapper().readTree(r.normalizedJson).path("needsReview").asBoolean(false);
    } catch (Exception e) {
      return false;
    }
  }

  /**
   * A person's decision on a run: the values they settled on are stored with the run and, with
   * {@code saveAsTestCase}, become the document's expected values. Blank values mean "the document has none".
   */
  @Transactional
  public ExtractionRun review(UUID runId, Map<String, Object> values, boolean saveAsTestCase, String user) {
    ExtractionRun run = runs.findById(runId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "run not found"));
    if (!"COMPLETED".equals(run.status) && !"FAILED".equals(run.status)) throw bad("the extraction is still running");
    Project p = project(run.projectId);
    Map<String, Object> settled = new LinkedHashMap<>();
    for (Field f : p.fields) {
      Object v = values == null ? null : values.get(f.name);
      settled.put(f.name, v instanceof String s && s.isBlank() ? null : v);
    }
    run.correctionsJson = write(settled);
    run.reviewedBy = user;
    run.reviewedAt = Instant.now();
    if (saveAsTestCase) saveTestCase(run.documentId, settled, user);
    if ("PROCESS".equals(run.kind) && run.processInstanceKey != null) {
      // The instance waits in "Review extraction": hand the reviewed values back to it so it can finish.
      try {
        camunda.completeReviewTask(run.processInstanceKey, Map.of("reviewedData", settled, "reviewedBy", user));
      } catch (Exception e) {
        log.warn("could not complete the review task of instance {}", run.processInstanceKey, e);
      }
    }
    return runs.save(run);
  }

  // ---- publish & processes -------------------------------------------------------------------

  @Transactional
  public TemplateVersion publish(UUID projectId, Double accuracy, String hubScope, String user) {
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
    tv.hubScope = hubScope == null ? "ORGANIZATION" : hubScope;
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
    return createProcess(templateVersionId, processId, processName, TemplateGenerator.Layout.MINIMAL, user);
  }

  @Transactional
  public ProcessDeployment createProcess(UUID templateVersionId, String processId, String processName, TemplateGenerator.Layout layout, String user) {
    TemplateVersion tv = version(templateVersionId);
    if (!tv.templateJson.contains(TemplateGenerator.CONNECTOR_TYPE))
      throw bad("version " + tv.version + " was published for the previous connector (io.camunda:idp-unstructured...): publish a new version to build a process from it");
    if (processId == null || !processId.matches("[A-Za-z_][A-Za-z0-9_.-]{0,100}")) throw bad("process id must be a valid BPMN id");
    Project snapshot = projectAsPublished(tv);
    String xml = generator.starterProcessXml(tv, snapshot, processId, processName == null || processName.isBlank() ? processId : processName, layout);
    JsonNode res = camunda.deploy(Map.of(processId + ".bpmn", xml.getBytes(StandardCharsets.UTF_8)));
    JsonNode def = null;
    for (JsonNode d : res.path("deployments")) if (d.hasNonNull("processDefinition")) def = d.get("processDefinition");
    if (def == null) throw new IllegalStateException("deployment returned no process definition: " + res);
    ProcessDeployment pd = new ProcessDeployment();
    pd.templateVersionId = tv.id;
    pd.processId = processId;
    pd.layout = layout.name();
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
            f.pattern = item.hasNonNull("pattern") ? item.get("pattern").asText() : null;
            if (item.has("allowedValues") && item.get("allowedValues").size() > 0) f.allowedValues = item.get("allowedValues").toString();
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
  @Transactional
  public String startProcess(UUID deploymentId, String fileName, String contentType, byte[] content, String user) {
    ProcessDeployment pd = processDeployment(deploymentId);
    TemplateVersion tv = version(pd.templateVersionId);
    String type = contentType == null || contentType.isBlank() ? "application/pdf" : contentType;
    JsonNode ref = camunda.uploadDocument(content, fileName, type);
    JsonNode res = camunda.createInstance(pd.processId, Map.of("document", ref, "sourceFile", fileName), false, List.of());
    String key = res.path("processInstanceKey").asText();
    // Keep the document and a run for the instance: when the process asks for a review it shows up in the review queue.
    StoredDocument d = new StoredDocument();
    d.projectId = tv.projectId;
    d.fileName = fileName;
    d.contentType = type;
    d.sizeBytes = content.length;
    d.content = content;
    d.uploadedBy = user;
    d.source = "PROCESS";
    documents.save(d);
    ExtractionRun run = new ExtractionRun();
    run.projectId = tv.projectId;
    run.documentId = d.id;
    run.deploymentId = pd.id;
    run.modelId = tv.modelId;
    run.extractorType = tv.extractorType;
    run.kind = "PROCESS";
    run.status = "RUNNING";
    run.processInstanceKey = key;
    run.startedBy = user;
    runs.save(run);
    return key;
  }

  /**
   * Reads the result of the instances still running: once the process has its extraction variables the run gets the
   * same verdicts as a run made in the hub; an instance that ended without a result is marked failed.
   */
  void refreshProcessRuns(UUID projectId) {
    for (ExtractionRun run : runs.findByProjectIdAndKindAndStatus(projectId, "PROCESS", "RUNNING")) {
      try {
        Map<String, Object> inst = instance(run.processInstanceKey);
        JsonNode vars = json.valueToTree(inst.get("variables"));
        String state = String.valueOf(inst.get("state"));
        if (vars.path("extractedData").isObject()) {
          JsonNode data = vars.get("extractedData");
          Project p = projectAsPublished(version(processDeployment(run.deploymentId).templateVersionId));
          Map<String, Object> typed = new LinkedHashMap<>();
          for (Field f : p.fields) typed.put(f.name, ResultNormalizer.value(f.type, data.get(f.name)));
          JsonNode details = vars.path("extractionDetails");
          Map<String, ResultNormalizer.FieldValidation> verdict = ResultNormalizer.validation(p.fields, typed, details, p.confidenceThreshold);
          ObjectNode out = json.createObjectNode();
          out.set("data", json.valueToTree(typed));
          out.set("missingRequired", vars.path("extractionMissingFields").isArray() ? vars.get("extractionMissingFields") : json.createArrayNode());
          out.set("lowConfidence", vars.path("extractionLowConfidenceFields").isArray() ? vars.get("extractionLowConfidenceFields") : json.createArrayNode());
          out.set("invalid", vars.path("extractionInvalidFields").isArray() ? vars.get("extractionInvalidFields") : json.createArrayNode());
          out.set("validation", json.valueToTree(verdict));
          out.put("needsReview", ResultNormalizer.needsReview(verdict));
          run.status = "COMPLETED";
          run.rawJson = data.toString();
          run.normalizedJson = out.toString();
          if (details.isObject()) run.detailsJson = details.toString();
          if (vars.path("extractionMetadata").path("tokenUsage").isNumber()) run.totalTokens = vars.get("extractionMetadata").get("tokenUsage").asInt();
          // the connector's own measure of the extraction: the wall clock since the start would also count the
          // time until somebody read the result here
          JsonNode took = vars.path("extractionMetadata").path("latencyMs");
          run.latencyMs = took.isNumber() ? took.asLong() : null;
          runs.save(run);
        } else if (vars.has("extractionError") || (!"ACTIVE".equals(state) && !"UNKNOWN".equals(state))) {
          run.status = "FAILED";
          run.error = truncate(vars.path("extractionError").asText("the instance ended without an extraction result"), 2000);
          run.errorCode = vars.hasNonNull("extractionErrorCode") ? vars.get("extractionErrorCode").asText() : null;
          runs.save(run);
        }
      } catch (Exception e) {
        log.warn("cannot read instance {} of run {}", run.processInstanceKey, run.id, e);
      }
    }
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
