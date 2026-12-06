package io.leo.idphub.idp;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "idp_extraction_run")
public class ExtractionRun {
  @Id public UUID id = UUID.randomUUID();
  @Column(name = "project_id") public UUID projectId;
  @Column(name = "document_id") public UUID documentId;
  @Column(name = "model_id") public String modelId;
  @Column(name = "extractor_type") public String extractorType;
  public String status; // COMPLETED | FAILED
  @Column(name = "raw_json") public String rawJson;
  @Column(name = "normalized_json") public String normalizedJson;
  /** fieldDetails of the connector: page, quote, grounded, confidence per field. */
  @Column(name = "details_json") public String detailsJson;
  /** EXTRACT (a person extracting in the hub), VALIDATE (test-case run), COMPARE (model comparison) or PROCESS (an instance of a generated process; status RUNNING until its result is read). EXTRACT and PROCESS runs enter the review queue. */
  public String kind = "EXTRACT";
  public String error;
  /** The connector's error code when the run failed (PDF_UNREADABLE, NO_TEXT_LAYER, ...). */
  @Column(name = "error_code") public String errorCode;
  @Column(name = "total_tokens") public Integer totalTokens;
  @Column(name = "latency_ms") public Long latencyMs;
  /** The generated process this run belongs to (kind PROCESS). */
  @Column(name = "deployment_id") public UUID deploymentId;
  @Column(name = "process_instance_key") public String processInstanceKey;
  @Column(name = "started_by") public String startedBy;
  @Column(name = "started_at") public Instant startedAt = Instant.now();
  /** Set when a person has looked at the flagged values: who, when and the values they settled on. */
  @Column(name = "reviewed_by") public String reviewedBy;
  @Column(name = "reviewed_at") public Instant reviewedAt;
  @Column(name = "corrections_json") public String correctionsJson;
}
