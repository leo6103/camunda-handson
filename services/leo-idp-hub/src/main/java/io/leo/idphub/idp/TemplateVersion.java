package io.leo.idphub.idp;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "idp_template_version")
public class TemplateVersion {
  @Id public UUID id = UUID.randomUUID();
  @Column(name = "project_id") public UUID projectId;
  public int version;
  @Column(name = "template_id") public String templateId;
  @Column(name = "template_json") public String templateJson;
  @Column(name = "model_id") public String modelId;
  @Column(name = "extractor_type") public String extractorType;
  public Double accuracy;
  @Column(name = "published_by") public String publishedBy;
  @Column(name = "published_at") public Instant publishedAt = Instant.now();
  /** WORKSPACE or ORGANIZATION: how the version is published in Camunda Hub (see V6). */
  @Column(name = "hub_scope") public String hubScope = "ORGANIZATION";
  @Column(name = "hub_version_key") public String hubVersionKey;
  @Column(name = "hub_synced_at") public Instant hubSyncedAt;
  @Column(name = "hub_error") public String hubError;
}
