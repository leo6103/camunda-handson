package io.leo.idphub.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.leo.idphub.camunda.CamundaClient;
import io.leo.idphub.config.LeoProperties;
import io.leo.idphub.idp.ExtractionRun;
import io.leo.idphub.hub.HubSyncService;
import io.leo.idphub.idp.IdpService;
import io.leo.idphub.idp.StoredDocument;
import io.leo.idphub.idp.TemplateVersion;
import io.leo.idphub.web.Dtos.*;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
public class ApiController {

  private final IdpService idp;
  private final LeoProperties props;
  private final CamundaClient camunda;
  private final ObjectMapper json;
  private final HubSyncService hubSync;

  public ApiController(IdpService idp, LeoProperties props, CamundaClient camunda, ObjectMapper json, HubSyncService hubSync) {
    this.hubSync = hubSync;
    this.idp = idp;
    this.props = props;
    this.camunda = camunda;
    this.json = json;
  }

  private static String user(Jwt jwt) {
    String u = jwt.getClaimAsString("preferred_username");
    return u != null ? u : jwt.getSubject();
  }

  // ---- bootstrap -----------------------------------------------------------------------------

  /** Unauthenticated: tells the SPA where to log in. */
  @GetMapping("/public/config")
  public Map<String, Object> config() {
    return Map.of("keycloakUrl", props.keycloak().url(), "realm", props.keycloak().realm(),
        "clientId", props.keycloak().clientId());
  }

  @GetMapping("/me")
  public Map<String, Object> me(@AuthenticationPrincipal Jwt jwt) {
    return Map.of("username", user(jwt), "name", String.valueOf(jwt.getClaimAsString("name")),
        "models", props.idp().models(), "extractors", props.idp().extractors(),
        "readOnly", io.leo.idphub.config.ReadOnly.of(jwt));
  }

  // ---- projects ------------------------------------------------------------------------------

  @GetMapping("/projects")
  public List<ProjectDto> projects() {
    return idp.listProjects().stream().map(ProjectDto::of).toList();
  }

  @PostMapping("/projects")
  @ResponseStatus(HttpStatus.CREATED)
  public ProjectDto create(@RequestBody IdpService.ProjectInput in, @AuthenticationPrincipal Jwt jwt) {
    return ProjectDto.of(idp.createProject(in, user(jwt)));
  }

  @GetMapping("/projects/{id}")
  public ProjectDto project(@PathVariable UUID id) {
    return ProjectDto.of(idp.project(id));
  }

  @PutMapping("/projects/{id}")
  public ProjectDto update(@PathVariable UUID id, @RequestBody IdpService.ProjectInput in) {
    return ProjectDto.of(idp.updateProject(id, in));
  }

  @DeleteMapping("/projects/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void delete(@PathVariable UUID id) {
    idp.deleteProject(id);
  }

  @PutMapping("/projects/{id}/fields")
  public ProjectDto fields(@PathVariable UUID id, @RequestBody SaveFieldsRequest req) {
    return ProjectDto.of(idp.saveFields(id, req.fields() == null ? List.of() : req.fields()));
  }

  // ---- documents & test cases ----------------------------------------------------------------

  @GetMapping("/projects/{id}/documents")
  public List<DocumentDto> documents(@PathVariable UUID id) {
    return idp.documents(id).stream().map(this::documentDto).toList();
  }

  @PostMapping(path = "/projects/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  public DocumentDto upload(@PathVariable UUID id, @RequestParam("file") MultipartFile file, @AuthenticationPrincipal Jwt jwt)
      throws IOException {
    return documentDto(idp.addDocument(id, file.getOriginalFilename(), file.getContentType(), file.getBytes(), user(jwt)));
  }

  @GetMapping("/documents/{id}/content")
  public ResponseEntity<byte[]> content(@PathVariable UUID id) {
    StoredDocument d = idp.document(id);
    return ResponseEntity.ok().contentType(MediaType.parseMediaType(d.contentType))
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename(d.fileName).build().toString())
        .body(d.content);
  }

  @DeleteMapping("/documents/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void deleteDocument(@PathVariable UUID id) {
    idp.deleteDocument(id);
  }

  @PutMapping("/documents/{id}/test-case")
  public DocumentDto saveTestCase(@PathVariable UUID id, @RequestBody Map<String, Object> expected, @AuthenticationPrincipal Jwt jwt) {
    idp.saveTestCase(id, expected, user(jwt));
    return documentDto(idp.document(id));
  }

  @DeleteMapping("/documents/{id}/test-case")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void deleteTestCase(@PathVariable UUID id) {
    idp.deleteTestCase(id);
  }

  private DocumentDto documentDto(StoredDocument d) {
    return new DocumentDto(d.id, d.fileName, d.contentType, d.sizeBytes, d.uploadedBy, d.uploadedAt, idp.expected(d.id));
  }

  // ---- extraction & validation ---------------------------------------------------------------

  @PostMapping("/projects/{id}/documents/{documentId}/extract")
  public RunDto extract(@PathVariable UUID id, @PathVariable UUID documentId, @AuthenticationPrincipal Jwt jwt) {
    return runDto(idp.extract(id, documentId, user(jwt)), null);
  }

  @GetMapping("/projects/{id}/runs")
  public List<RunDto> runs(@PathVariable UUID id) {
    return runDtos(idp.runs(id));
  }

  @PostMapping("/projects/{id}/validate")
  public IdpService.Validation validate(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
    return idp.validate(id, user(jwt));
  }

  /** What the project's last validation and last model comparison showed, so the Validate screen survives a reload. */
  @GetMapping("/projects/{id}/validation")
  public Map<String, Object> lastValidation(@PathVariable UUID id) {
    Map<String, Object> out = new java.util.LinkedHashMap<>();
    out.put("validation", idp.lastValidation(id));
    out.put("comparison", idp.lastComparison(id));
    return out;
  }

  /** The same test cases run with each of the models, for a side-by-side table. */
  @PostMapping("/projects/{id}/compare")
  public List<IdpService.Validation> compare(@PathVariable UUID id, @RequestBody CompareRequest req, @AuthenticationPrincipal Jwt jwt) {
    return idp.compare(id, req.models(), user(jwt));
  }

  // ---- review --------------------------------------------------------------------------------

  /** Extractions that a person still has to check (a flagged value, not reviewed yet). */
  @GetMapping("/projects/{id}/review")
  public List<RunDto> reviewQueue(@PathVariable UUID id) {
    return runDtos(idp.reviewQueue(id));
  }

  /** The reviewer's values for one run; with saveAsTestCase they become the document's expected values. */
  @PostMapping("/runs/{id}/review")
  public RunDto review(@PathVariable UUID id, @RequestBody ReviewRequest req, @AuthenticationPrincipal Jwt jwt) {
    return runDto(idp.review(id, req.values(), req.saveAsTestCase(), user(jwt)), null);
  }

  private List<RunDto> runDtos(List<ExtractionRun> list) {
    Map<UUID, String> names = idp.fileNames(list.stream().map(r -> r.documentId).filter(java.util.Objects::nonNull).distinct().toList());
    return list.stream().map(r -> runDto(r, names.get(r.documentId))).toList();
  }

  private RunDto runDto(ExtractionRun r, String documentName) {
    if (documentName == null && r.documentId != null) documentName = idp.fileNames(List.of(r.documentId)).get(r.documentId);
    return new RunDto(r.id, r.documentId, documentName, r.modelId, r.extractorType, r.status, tree(r.rawJson), tree(r.normalizedJson), tree(r.detailsJson),
        r.error, r.errorCode, r.totalTokens, r.latencyMs, r.processInstanceKey,
        r.processInstanceKey == null ? null : camunda.operateUrl(r.processInstanceKey), r.startedBy, r.startedAt,
        r.kind, r.reviewedBy, r.reviewedAt, tree(r.correctionsJson));
  }

  private JsonNode tree(String s) {
    try {
      return s == null ? null : json.readTree(s);
    } catch (Exception e) {
      return null;
    }
  }

  // ---- templates & processes -----------------------------------------------------------------

  @PostMapping("/projects/{id}/versions")
  @ResponseStatus(HttpStatus.CREATED)
  public VersionDto publish(@PathVariable UUID id, @RequestBody(required = false) PublishRequest req, @AuthenticationPrincipal Jwt jwt) {
    String scope = req == null || req.scope() == null ? "ORGANIZATION" : req.scope().toUpperCase(java.util.Locale.ROOT);
    if (!scope.equals("WORKSPACE") && !scope.equals("ORGANIZATION"))
      throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "scope must be WORKSPACE or ORGANIZATION");
    TemplateVersion tv = idp.publish(id, req == null ? null : req.accuracy(), scope, user(jwt));
    // Straight into Camunda Hub when configured; a Hub outage never undoes the publish (the error is kept on the version).
    return VersionDto.of(hubSync.autoSync() ? hubSync.autoSync(tv.id) : tv);
  }

  /** Where templates go in Camunda Hub, and whether the credentials work. */
  @GetMapping("/hub")
  public HubSyncService.Status hub() {
    return hubSync.status();
  }

  /** (Re)publish one version into Camunda Hub. */
  @PostMapping("/versions/{id}/hub")
  public VersionDto syncToHub(@PathVariable UUID id) {
    return VersionDto.of(hubSync.sync(id));
  }

  @GetMapping("/projects/{id}/versions")
  public List<VersionDto> versions(@PathVariable UUID id) {
    return idp.versions(id).stream().map(VersionDto::of).toList();
  }

  /** The element template itself: download it into Desktop Modeler or upload it to Camunda Hub. */
  @GetMapping(path = "/versions/{id}/template", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<String> template(@PathVariable UUID id) {
    TemplateVersion t = idp.version(id);
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
            .filename(t.templateId + "-v" + t.version + ".json").build().toString())
        .body(t.templateJson);
  }

  @PostMapping("/versions/{id}/processes")
  @ResponseStatus(HttpStatus.CREATED)
  public ProcessDto createProcess(@PathVariable UUID id, @RequestBody CreateProcessRequest req, @AuthenticationPrincipal Jwt jwt) {
    io.leo.idphub.idp.TemplateGenerator.Layout layout;
    try {
      layout = req.layout() == null || req.layout().isBlank() ? io.leo.idphub.idp.TemplateGenerator.Layout.MINIMAL
          : io.leo.idphub.idp.TemplateGenerator.Layout.valueOf(req.layout().toUpperCase(java.util.Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "layout must be MINIMAL or REVIEW");
    }
    return ProcessDto.of(idp.createProcess(id, req.processId(), req.processName(), layout, user(jwt)));
  }

  @GetMapping("/projects/{id}/processes")
  public List<ProcessDto> processes(@PathVariable UUID id) {
    return idp.processes(id).stream().map(ProcessDto::of).toList();
  }

  @GetMapping(path = "/processes/{id}/bpmn", produces = MediaType.APPLICATION_XML_VALUE)
  public ResponseEntity<String> bpmn(@PathVariable UUID id) {
    var pd = idp.processDeployment(id);
    return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,
        ContentDisposition.attachment().filename(pd.processId + ".bpmn").build().toString()).body(pd.bpmnXml);
  }

  @PostMapping(path = "/processes/{id}/instances", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  public Map<String, String> start(@PathVariable UUID id, @RequestParam("file") MultipartFile file, @AuthenticationPrincipal Jwt jwt) throws IOException {
    String key = idp.startProcess(id, file.getOriginalFilename(), file.getContentType(), file.getBytes(), user(jwt));
    return Map.of("processInstanceKey", key, "operateUrl", camunda.operateUrl(key));
  }

  @GetMapping("/instances/{key}")
  public Map<String, Object> instance(@PathVariable String key) {
    return idp.instance(key);
  }
}
