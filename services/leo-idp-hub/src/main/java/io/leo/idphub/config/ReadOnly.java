package io.leo.idphub.config;

import java.util.Collection;
import java.util.Map;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * A read-only account (the public guest): Keycloak realm role {@code leo-idp-hub-readonly} in the token. It can look
 * at everything (GET) but not change anything or run a model (every other method is refused in SecurityConfig).
 */
public final class ReadOnly {
  public static final String ROLE = "leo-idp-hub-readonly";
  public static final String MESSAGE = "This is a read-only guest account: you can look around, changes and extractions are off.";

  private ReadOnly() {}

  public static boolean of(Jwt jwt) {
    if (jwt == null) return false;
    Object realm = jwt.getClaims().get("realm_access");
    return realm instanceof Map<?, ?> m && m.get("roles") instanceof Collection<?> roles && roles.contains(ROLE);
  }
}
