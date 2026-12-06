package io.leo.idphub.camunda;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.leo.idphub.config.LeoProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * Camunda 8 REST API v2 with the hub's own client-credentials token. Deliberately not the user's
 * token: Hub's IDP hangs when a user token expires under a long-lived worker (docs/issues/ISSUE-001).
 */
@Component
public class CamundaClient {

  private final LeoProperties.Camunda cfg;
  private final ObjectMapper json;
  private final RestClient rest;
  private final RestClient tokenRest;
  private String token;
  private Instant tokenExpiresAt = Instant.EPOCH;

  public CamundaClient(LeoProperties props, ObjectMapper json) {
    this.cfg = props.camunda();
    this.json = json;
    var factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(Duration.ofSeconds(5));
    // Extraction waits for the instance to complete (awaitCompletion), so reads may take minutes.
    factory.setReadTimeout(cfg.extractionTimeout().plusSeconds(15));
    this.rest = RestClient.builder().baseUrl(cfg.restUrl()).requestFactory(factory).build();
    this.tokenRest = RestClient.create();
  }

  private synchronized String token() {
    if (token != null && Instant.now().isBefore(tokenExpiresAt.minusSeconds(30))) return token;
    MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
    form.add("grant_type", "client_credentials");
    form.add("client_id", cfg.clientId());
    form.add("client_secret", cfg.clientSecret());
    form.add("audience", cfg.audience());
    JsonNode res = tokenRest.post().uri(cfg.tokenUrl()).contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .body(form).retrieve().body(JsonNode.class);
    token = res.path("access_token").asText();
    tokenExpiresAt = Instant.now().plusSeconds(res.path("expires_in").asLong(300));
    return token;
  }

  /** POST /documents: returns the document reference to put into a process variable. */
  public JsonNode uploadDocument(byte[] content, String fileName, String contentType) {
    MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
    parts.add("file", new NamedBytes(content, fileName, contentType));
    parts.add("metadata", Map.of("contentType", contentType, "fileName", fileName));
    return rest.post().uri("/documents").headers(h -> h.setBearerAuth(token()))
        .contentType(MediaType.MULTIPART_FORM_DATA).body(parts).retrieve().body(JsonNode.class);
  }

  /** POST /deployments with several resources in one deployment. */
  public JsonNode deploy(Map<String, byte[]> resources) {
    MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
    resources.forEach((name, bytes) -> parts.add("resources", new NamedBytes(bytes, name, "application/octet-stream")));
    return rest.post().uri("/deployments").headers(h -> h.setBearerAuth(token()))
        .contentType(MediaType.MULTIPART_FORM_DATA).body(parts).retrieve().body(JsonNode.class);
  }

  /** POST /process-instances, optionally waiting for completion and returning the listed variables. */
  public JsonNode createInstance(String processId, Map<String, Object> variables, boolean awaitCompletion, List<String> fetchVariables) {
    var body = new java.util.LinkedHashMap<String, Object>();
    body.put("processDefinitionId", processId);
    body.put("variables", variables);
    if (awaitCompletion) {
      body.put("awaitCompletion", true);
      body.put("requestTimeout", cfg.extractionTimeout().toMillis());
      body.put("fetchVariables", fetchVariables);
    }
    return rest.post().uri("/process-instances").headers(h -> h.setBearerAuth(token()))
        .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
  }

  public JsonNode search(String path, Map<String, Object> filter) {
    return rest.post().uri(path).headers(h -> h.setBearerAuth(token())).contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("filter", filter, "page", Map.of("limit", 100))).retrieve().body(JsonNode.class);
  }

  /** Completes the open "Review extraction" user task of an instance with the reviewer's values (no-op when none is open). */
  public void completeReviewTask(String processInstanceKey, Map<String, Object> variables) {
    JsonNode task = search("/user-tasks/search", Map.of("processInstanceKey", processInstanceKey, "state", "CREATED")).path("items").path(0);
    if (!task.hasNonNull("userTaskKey")) return;
    rest.post().uri("/user-tasks/{key}/completion", task.get("userTaskKey").asText()).headers(h -> h.setBearerAuth(token()))
        .contentType(MediaType.APPLICATION_JSON).body(Map.of("variables", variables)).retrieve().toBodilessEntity();
  }

  /** How many element instances of a process definition are active, completed, canceled or in incident, per element id. */
  public JsonNode elementStatistics(String processDefinitionKey) {
    return rest.post().uri("/process-definitions/{key}/statistics/element-instances", processDefinitionKey).headers(h -> h.setBearerAuth(token()))
        .contentType(MediaType.APPLICATION_JSON).body(Map.of("filter", Map.of())).retrieve().body(JsonNode.class);
  }

  public void cancelInstance(String key) {
    rest.post().uri("/process-instances/{key}/cancellation", key).headers(h -> h.setBearerAuth(token()))
        .contentType(MediaType.APPLICATION_JSON).body(Map.of()).retrieve().toBodilessEntity();
  }

  public String operateUrl(String processInstanceKey) {
    return cfg.operateUrl() + "/processes/" + processInstanceKey;
  }

  public ObjectMapper json() {
    return json;
  }

  /** A multipart file part with a file name (ByteArrayResource has none by default). */
  private static final class NamedBytes extends ByteArrayResource {
    private final String name;

    NamedBytes(byte[] bytes, String name, String contentType) {
      super(bytes);
      this.name = name;
    }

    @Override
    public String getFilename() {
      return name;
    }
  }
}
