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
  public String error;
  @Column(name = "total_tokens") public Integer totalTokens;
  @Column(name = "latency_ms") public Long latencyMs;
  @Column(name = "process_instance_key") public String processInstanceKey;
  @Column(name = "started_by") public String startedBy;
  @Column(name = "started_at") public Instant startedAt = Instant.now();
}
