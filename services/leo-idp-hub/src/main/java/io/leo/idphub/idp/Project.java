package io.leo.idphub.idp;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

// Entities use public fields: a PoC with no behaviour on the entities, mapped to DTOs at the edge.
@Entity
@Table(name = "idp_project")
public class Project {
  @Id public UUID id = UUID.randomUUID();
  public String name;
  public String description;
  @Column(name = "extractor_type") public String extractorType = "pdfBox";
  @Column(name = "model_id") public String modelId = "gpt-4.1";
  @Column(name = "confidence_threshold") public double confidenceThreshold = 0.9;
  @Column(name = "hub_project_key") public String hubProjectKey;
  @Column(name = "hub_file_key") public String hubFileKey;
  @Column(name = "created_by") public String createdBy;
  @Column(name = "created_at") public Instant createdAt = Instant.now();
  @Column(name = "updated_at") public Instant updatedAt = Instant.now();

  @OneToMany(mappedBy = "project", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
  @OrderBy("position")
  public List<Field> fields = new ArrayList<>();
}
