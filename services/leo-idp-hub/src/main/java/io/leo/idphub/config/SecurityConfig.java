package io.leo.idphub.config;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.boot.autoconfigure.security.oauth2.resource.OAuth2ResourceServerProperties;

/**
 * The browser logs in against Keycloak (public client {@code leo-idp-hub}, PKCE) and calls /api with
 * the access token. Static files and /api/public are open so the SPA can bootstrap its login.
 */
@Configuration
public class SecurityConfig {

  @Bean
  SecurityFilterChain api(HttpSecurity http) throws Exception {
    http.csrf(c -> c.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(a -> a
            .requestMatchers("/api/public/**", "/actuator/health/**", "/actuator/health", "/actuator/prometheus").permitAll()
            .requestMatchers(HttpMethod.GET, "/api/**").authenticated()
            // anything that changes data or runs a model: not for a read-only account
            .requestMatchers("/api/**").access((auth, ctx) -> new AuthorizationDecision(
                auth.get() instanceof JwtAuthenticationToken t && !ReadOnly.of(t.getToken())))
            .anyRequest().permitAll())
        .exceptionHandling(e -> e.accessDeniedHandler((req, res, ex) -> {
          res.setStatus(403);
          res.setContentType("application/json");
          res.getWriter().write("{\"status\":403,\"message\":\"" + ReadOnly.MESSAGE + "\"}");
        }))
        .oauth2ResourceServer(o -> o.jwt(j -> {}));
    return http.build();
  }

  /** Keys come from the internal Keycloak URL, but tokens carry the public issuer (KC_HOSTNAME). */
  @Bean
  JwtDecoder jwtDecoder(OAuth2ResourceServerProperties props, LeoProperties leo) {
    NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(props.getJwt().getJwkSetUri()).build();
    OAuth2TokenValidator<Jwt> audience = jwt -> {
      String clientId = leo.keycloak().clientId();
      List<String> aud = jwt.getAudience() == null ? List.of() : jwt.getAudience();
      boolean ok = aud.contains(clientId) || clientId.equals(jwt.getClaimAsString("azp"));
      return ok ? OAuth2TokenValidatorResult.success()
          : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "token is not for " + clientId, null));
    };
    decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
        JwtValidators.createDefaultWithIssuer(leo.keycloak().issuer()), audience));
    return decoder;
  }
}
