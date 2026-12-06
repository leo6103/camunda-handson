package io.leo.idphub.idp;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** The result of the last validation (kind VALIDATE, one result) or model comparison (kind COMPARE, a list) of a project. */
@Entity
@Table(name = "idp_validation")
public class SavedValidation {
  @Id public UUID id = UUID.randomUUID();
  @Column(name = "project_id") public UUID projectId;
  public String kind;
  @Column(name = "result_json") public String resultJson;
  @Column(name = "created_by") public String createdBy;
  @Column(name = "created_at") public Instant createdAt = Instant.now();
}
