package io.leo.idphub.hub;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.leo.idphub.config.LeoProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * Camunda Hub's public API v2 (/api/v2) with the hub's own client-credentials token. The token's
 * permissions (create/read/update/delete:* on web-modeler-public-api) come from Identity, not Keycloak.
 */
@Component
public class HubClient {

  private final LeoProperties.Hub cfg;
  private final ObjectMapper json;
  private final RestClient rest;
  private final RestClient tokenRest = RestClient.create();
  private String token;
  private Instant tokenExpiresAt = Instant.EPOCH;

  public HubClient(LeoProperties props, ObjectMapper json) {
    this.cfg = props.hub();
    this.json = json;
    // java.net.http, not HttpURLConnection: the latter cannot send PATCH (updating a file).
    var factory = new JdkClientHttpRequestFactory(java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
    factory.setReadTimeout(Duration.ofSeconds(30));
    this.rest = RestClient.builder().baseUrl(cfg.apiUrl()).requestFactory(factory).build();
  }

  public boolean enabled() {
    return cfg.enabled();
  }

  private synchronized String token() {
    if (token != null && Instant.now().isBefore(tokenExpiresAt.minusSeconds(30))) return token;
    MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
    form.add("grant_type", "client_credentials");
    form.add("client_id", cfg.clientId());
    form.add("client_secret", cfg.clientSecret());
    JsonNode res = tokenRest.post().uri(cfg.tokenUrl()).contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .body(form).retrieve().body(JsonNode.class);
    token = res.path("access_token").asText();
    tokenExpiresAt = Instant.now().plusSeconds(res.path("expires_in").asLong(300));
    return token;
  }

  private JsonNode post(String path, Object body) {
    return rest.post().uri(path).headers(h -> h.setBearerAuth(token())).contentType(MediaType.APPLICATION_JSON)
        .body(body).retrieve().body(JsonNode.class);
  }

  /** Which organization the credentials are authorized for; also proves the token and its audience work. */
  public JsonNode info() {
    return rest.get().uri("/info").headers(h -> h.setBearerAuth(token())).retrieve().body(JsonNode.class);
  }

  /** The workspace whose key or name is {@code keyOrName}; the first workspace when that is blank. */
  public JsonNode workspace(String keyOrName) {
    JsonNode res = post("/workspaces/search", Map.of());
    for (JsonNode w : res.path("items")) {
      if (keyOrName == null || keyOrName.isBlank() || keyOrName.equals(w.path("workspaceKey").asText())
          || keyOrName.equalsIgnoreCase(w.path("name").asText())) return w;
    }
    throw new IllegalStateException("no Hub workspace "
        + (keyOrName == null || keyOrName.isBlank() ? "(none exist)" : "'" + keyOrName + "'"));
  }

  /** The project called {@code name} in the workspace, created when it does not exist yet. */
  public JsonNode ensureProject(String workspaceKey, String name) {
    var filter = new LinkedHashMap<String, Object>();
    filter.put("workspaceKey", Map.of("$eq", workspaceKey));
    filter.put("name", Map.of("$eq", name));
    JsonNode res = post("/projects/search", Map.of("filter", filter));
    for (JsonNode p : res.path("items")) if (name.equals(p.path("name").asText())) return p;
    return post("/projects", Map.of("name", name, "workspaceKey", workspaceKey));
  }

  public JsonNode createFile(String projectKey, String name, String content) {
    return post("/files", Map.of("name", name, "projectKey", projectKey, "type", "element-template", "content", content));
  }

  /** The file, or null when it was deleted in Hub. */
  public JsonNode file(String fileKey) {
    try {
      return rest.get().uri("/files/{k}", fileKey).headers(h -> h.setBearerAuth(token())).retrieve().body(JsonNode.class);
    } catch (org.springframework.web.client.HttpClientErrorException.NotFound e) {
      return null;
    }
  }

  public JsonNode updateFile(String fileKey, String content, int revision) {
    return rest.patch().uri("/files/{k}", fileKey).headers(h -> h.setBearerAuth(token()))
        .contentType(MediaType.APPLICATION_JSON).body(Map.of("content", content, "revision", revision))
        .retrieve().body(JsonNode.class);
  }

  /** A Hub version of the file; organizationPublic puts it on the "Choose element template" list for everyone. */
  public JsonNode createVersion(String fileKey, String name, String description, boolean organizationPublic) {
    return post("/versions", Map.of("fileKey", fileKey, "name", name, "description", description,
        "organizationPublic", organizationPublic));
  }

  public String webUrl() {
    return cfg.webUrl();
  }
}
