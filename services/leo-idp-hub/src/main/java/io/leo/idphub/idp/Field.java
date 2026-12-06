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
  /** Rules on top of the type, for STRING fields: a regex the value must contain a match of, and the values that are allowed. */
  public String pattern;
  /** JSON array of allowed values, null when any value is fine. */
  @Column(name = "allowed_values") public String allowedValues;

  public boolean hasRules() {
    return (pattern != null && !pattern.isBlank()) || !allowed().isEmpty();
  }

  public java.util.List<String> allowed() {
    if (allowedValues == null || allowedValues.isBlank()) return java.util.List.of();
    try {
      return new com.fasterxml.jackson.databind.ObjectMapper().readValue(allowedValues, new com.fasterxml.jackson.core.type.TypeReference<java.util.List<String>>() {});
    } catch (Exception e) {
      return java.util.List.of();
    }
  }
}
