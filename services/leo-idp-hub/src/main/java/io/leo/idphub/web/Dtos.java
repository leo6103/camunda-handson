package io.leo.idphub.web;

import com.fasterxml.jackson.databind.JsonNode;
import io.leo.idphub.idp.*;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** What the API returns: entities mapped at the edge, no lazy loading or byte arrays leak out. */
public final class Dtos {
  private Dtos() {}

  public record FieldDto(String name, FieldType type, String prompt, boolean required, String pattern, List<String> allowedValues) {
    static FieldDto of(Field f) {
      return new FieldDto(f.name, f.type, f.prompt, f.required, f.pattern, f.allowed());
    }
  }

  public record ProjectDto(UUID id, String name, String description, String extractorType, String modelId,
      double confidenceThreshold, String createdBy, Instant createdAt, Instant updatedAt, List<FieldDto> fields) {
    static ProjectDto of(Project p) {
      return new ProjectDto(p.id, p.name, p.description, p.extractorType, p.modelId, p.confidenceThreshold, p.createdBy, p.createdAt, p.updatedAt,
          p.fields.stream().map(FieldDto::of).toList());
    }
  }

  public record DocumentDto(UUID id, String fileName, String contentType, long sizeBytes, String uploadedBy,
      Instant uploadedAt, Map<String, Object> expected) {}

  public record RunDto(UUID id, UUID documentId, String documentName, String modelId, String extractorType, String status, JsonNode raw,
      JsonNode normalized, JsonNode details, String error, String errorCode, Integer totalTokens, Long latencyMs, String processInstanceKey,
      String operateUrl, String startedBy, Instant startedAt, String kind, String reviewedBy, Instant reviewedAt, JsonNode corrections) {}

  public record VersionDto(UUID id, int version, String templateId, String modelId, String extractorType,
      Double accuracy, String publishedBy, Instant publishedAt, String hubVersionKey, Instant hubSyncedAt, String hubError, String hubScope) {
    static VersionDto of(TemplateVersion t) {
      return new VersionDto(t.id, t.version, t.templateId, t.modelId, t.extractorType, t.accuracy, t.publishedBy, t.publishedAt,
          t.hubVersionKey, t.hubSyncedAt, t.hubError, t.hubScope);
    }
  }

  public record ProcessDto(UUID id, UUID templateVersionId, String processId, String processName,
      String processDefinitionKey, int processVersion, String deployedBy, Instant deployedAt, String layout) {
    static ProcessDto of(ProcessDeployment d) {
      return new ProcessDto(d.id, d.templateVersionId, d.processId, d.processName, d.processDefinitionKey,
          d.processVersion, d.deployedBy, d.deployedAt, d.layout);
    }
  }

  /** scope: WORKSPACE or ORGANIZATION (default), the two entries of Hub's Publish menu. */
  public record PublishRequest(Double accuracy, String scope) {}

  /** layout: MINIMAL (default) or REVIEW, see TemplateGenerator.Layout. */
  public record CreateProcessRequest(String processId, String processName, String layout) {}

  public record SaveFieldsRequest(List<IdpService.FieldInput> fields) {}

  public record ReviewRequest(Map<String, Object> values, boolean saveAsTestCase) {}

  public record CompareRequest(List<String> models) {}
}
