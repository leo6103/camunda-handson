package io.leo.idphub.idp;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public final class Repositories {
  private Repositories() {}

  public interface Projects extends JpaRepository<Project, UUID> {
    List<Project> findAllByOrderByUpdatedAtDesc();
  }

  public interface Documents extends JpaRepository<StoredDocument, UUID> {
    List<StoredDocument> findByProjectIdAndSourceOrderByUploadedAtAsc(UUID projectId, String source);

    /** id -> file name, without loading the files' bytes. */
    @org.springframework.data.jpa.repository.Query("select d.id, d.fileName from StoredDocument d where d.id in ?1")
    List<Object[]> fileNames(java.util.Collection<UUID> ids);
  }

  public interface TestCases extends JpaRepository<TestCase, UUID> {}

  public interface Runs extends JpaRepository<ExtractionRun, UUID> {
    List<ExtractionRun> findTop50ByProjectIdOrderByStartedAtDesc(UUID projectId);
    List<ExtractionRun> findByProjectIdAndKindOrderByStartedAtDesc(UUID projectId, String kind);
    List<ExtractionRun> findByProjectIdAndKindInOrderByStartedAtDesc(UUID projectId, List<String> kinds);
    List<ExtractionRun> findByProjectIdAndKindAndStatus(UUID projectId, String kind, String status);
  }

  public interface Validations extends JpaRepository<SavedValidation, UUID> {
    Optional<SavedValidation> findFirstByProjectIdAndKindOrderByCreatedAtDesc(UUID projectId, String kind);
  }

  public interface Templates extends JpaRepository<TemplateVersion, UUID> {
    List<TemplateVersion> findByProjectIdOrderByVersionDesc(UUID projectId);
    Optional<TemplateVersion> findFirstByProjectIdOrderByVersionDesc(UUID projectId);
  }

  public interface Deployments extends JpaRepository<ProcessDeployment, UUID> {
    List<ProcessDeployment> findByTemplateVersionIdInOrderByDeployedAtDesc(List<UUID> templateVersionIds);
  }
}
