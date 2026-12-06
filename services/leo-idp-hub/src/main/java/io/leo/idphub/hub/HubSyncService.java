package io.leo.idphub.hub;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.leo.idphub.config.LeoProperties;
import io.leo.idphub.idp.Project;
import io.leo.idphub.idp.Repositories;
import io.leo.idphub.idp.TemplateVersion;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Publishes our template versions into Camunda Hub: one element-template file per project in the
 * Hub project "Leo IDP Hub", and one Hub version (shared organization-wide) per version published
 * here. Nobody downloads, uploads or clicks "Publish" in Hub.
 */
@Service
public class HubSyncService {
  private static final Logger log = LoggerFactory.getLogger(HubSyncService.class);

  private final HubClient hub;
  private final Repositories.Projects projects;
  private final Repositories.Templates templates;
  private final LeoProperties.Hub cfg;
  private final ObjectMapper json;

  public HubSyncService(HubClient hub, Repositories.Projects projects, Repositories.Templates templates,
      LeoProperties props, ObjectMapper json) {
    this.hub = hub;
    this.projects = projects;
    this.templates = templates;
    this.cfg = props.hub();
    this.json = json;
  }

  public boolean enabled() {
    return hub.enabled();
  }

  public boolean autoSync() {
    return hub.enabled() && cfg.autoSync();
  }

  /** What the UI shows: is the sync configured, and where do the templates go. */
  public record Status(boolean enabled, boolean autoSync, String workspace, String project, String webUrl, String error) {}

  public Status status() {
    if (!enabled()) return new Status(false, false, null, cfg.project(), cfg.webUrl(), null);
    try {
      hub.info();
      return new Status(true, cfg.autoSync(), cfg.workspace(), cfg.project(), cfg.webUrl(), null);
    } catch (Exception e) {
      return new Status(true, cfg.autoSync(), cfg.workspace(), cfg.project(), cfg.webUrl(), describe(e));
    }
  }

  /** Never throws: used right after publishing, where a Hub outage must not undo the publish. */
  public TemplateVersion autoSync(UUID versionId) {
    try {
      return sync(versionId);
    } catch (Exception e) {
      log.warn("auto-sync of template version {} to Camunda Hub failed: {}", versionId, e.toString());
      return templates.findById(versionId).orElseThrow();
    }
  }

  /** Create or update the project's template file in Hub with this version, then create a Hub version. */
  public TemplateVersion sync(UUID versionId) {
    if (!enabled()) throw new ResponseStatusException(HttpStatus.CONFLICT,
        "Camunda Hub sync is off: set CAMUNDA_HUB_CLIENT_SECRET (see README)");
    TemplateVersion tv = templates.findById(versionId)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "template version not found"));
    try {
      Project p = projects.findById(tv.projectId).orElseThrow();
      String fileKey = upsertFile(p, tv);
      JsonNode v = hub.createVersion(fileKey, "v" + tv.version,
          "Published from Leo IDP Hub (" + tv.modelId + ", " + tv.extractorType + ")", !"WORKSPACE".equals(tv.hubScope));
      tv.hubVersionKey = v.path("versionKey").asText();
      tv.hubSyncedAt = Instant.now();
      tv.hubError = null;
      return templates.save(tv);
    } catch (RuntimeException e) {
      tv.hubError = describe(e);
      templates.save(tv);
      throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Camunda Hub: " + tv.hubError);
    }
  }

  private String upsertFile(Project p, TemplateVersion tv) {
    String name = p.name + ".json";
    if (p.hubFileKey != null) {
      JsonNode f = hub.file(p.hubFileKey);
      if (f != null) {
        hub.updateFile(p.hubFileKey, tv.templateJson, f.path("revision").asInt());
        return p.hubFileKey;
      }
      p.hubFileKey = null; // deleted in Hub: put it back
    }
    if (p.hubProjectKey == null) {
      JsonNode ws = hub.workspace(cfg.workspace());
      p.hubProjectKey = hub.ensureProject(ws.path("workspaceKey").asText(), cfg.project()).path("projectKey").asText();
    }
    p.hubFileKey = hub.createFile(p.hubProjectKey, name, tv.templateJson).path("fileKey").asText();
    projects.save(p);
    return p.hubFileKey;
  }

  /** Hub answers errors as problem+json; surface its detail rather than "400 Bad Request". */
  static String describe(Exception e) {
    if (e instanceof org.springframework.web.client.RestClientResponseException r) {
      String body = r.getResponseBodyAsString();
      return r.getStatusCode().value() + " " + (body.length() > 400 ? body.substring(0, 400) : body);
    }
    return String.valueOf(e.getMessage());
  }
}
