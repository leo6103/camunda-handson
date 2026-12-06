package io.leo.idphub.idp;

import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "idp_field")
public class Field {
  @Id public UUID id = UUID.randomUUID();
  @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "project_id") public Project project;
  public int position;
  public String name;
  @Enumerated(EnumType.STRING) @Column(name = "field_type") public FieldType type = FieldType.STRING;
  public String prompt;
  public boolean required;
}
