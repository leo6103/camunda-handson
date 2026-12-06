package io.leo.idphub.idp;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "idp_document")
public class StoredDocument {
  @Id public UUID id = UUID.randomUUID();
  @Column(name = "project_id") public UUID projectId;
  @Column(name = "file_name") public String fileName;
  @Column(name = "content_type") public String contentType;
  @Column(name = "size_bytes") public long sizeBytes;
  @Basic(fetch = FetchType.LAZY) @Column(name = "content") public byte[] content;
  /** SAMPLE (uploaded to design and validate) or PROCESS (sent through a generated process, kept for review). */
  public String source = "SAMPLE";
  @Column(name = "uploaded_by") public String uploadedBy;
  @Column(name = "uploaded_at") public Instant uploadedAt = Instant.now();
}
