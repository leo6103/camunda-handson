package io.leo.idphub.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "leo")
public record LeoProperties(Keycloak keycloak, Camunda camunda, Hub hub, Idp idp) {

  public record Keycloak(String url, String realm, String clientId) {
    public String issuer() {
      return url + "/realms/" + realm;
    }
  }

  /** The hub's own machine client: background calls never borrow a user's token (see docs/issues/ISSUE-001). */
  public record Camunda(
      String restUrl,
      String tokenUrl,
      String clientId,
      String clientSecret,
      String audience,
      String operateUrl,
      Duration extractionTimeout) {}

  /**
   * Camunda Hub's public API v2, used to publish our element templates into Hub (so they show up in
   * its "Choose element template" list). Off while clientSecret is empty.
   */
  public record Hub(
      String apiUrl,
      String tokenUrl,
      String clientId,
      String clientSecret,
      String workspace,
      String project,
      String webUrl,
      boolean autoSync) {
    public boolean enabled() {
      return clientSecret != null && !clientSecret.isBlank();
    }
  }

  public record Idp(List<String> models, List<String> extractors) {}
}
