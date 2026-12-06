package io.leo.idphub.idp;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "idp_process_deployment")
public class ProcessDeployment {
  @Id public UUID id = UUID.randomUUID();
  @Column(name = "template_version_id") public UUID templateVersionId;
  @Column(name = "process_id") public String processId;
  @Column(name = "process_name") public String processName;
  @Column(name = "process_definition_key") public String processDefinitionKey;
  @Column(name = "process_version") public int processVersion;
  /** MINIMAL or REVIEW, see TemplateGenerator.starterProcessXml. */
  public String layout = "MINIMAL";
  @Column(name = "bpmn_xml") public String bpmnXml;
  @Column(name = "deployed_by") public String deployedBy;
  @Column(name = "deployed_at") public Instant deployedAt = Instant.now();
}
