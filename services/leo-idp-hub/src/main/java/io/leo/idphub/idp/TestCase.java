package io.leo.idphub.idp;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "idp_test_case")
public class TestCase {
  @Id @Column(name = "document_id") public UUID documentId;
  @Column(name = "expected_json") public String expectedJson;
  @Column(name = "updated_by") public String updatedBy;
  @Column(name = "updated_at") public Instant updatedAt = Instant.now();
}
