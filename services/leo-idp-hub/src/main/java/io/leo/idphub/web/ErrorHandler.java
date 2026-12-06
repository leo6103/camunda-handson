package io.leo.idphub.web;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

/** Errors as {"message": ...} so the UI can show them in a toast. */
@RestControllerAdvice
public class ErrorHandler {

  @ExceptionHandler(ResponseStatusException.class)
  ResponseEntity<Map<String, String>> status(ResponseStatusException e) {
    return ResponseEntity.status(e.getStatusCode()).body(Map.of("message", String.valueOf(e.getReason())));
  }

  /** A call to the cluster failed: pass Camunda's own message through. */
  @ExceptionHandler(RestClientResponseException.class)
  ResponseEntity<Map<String, String>> camunda(RestClientResponseException e) {
    return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
        .body(Map.of("message", "Camunda: " + e.getStatusCode().value() + " " + e.getResponseBodyAsString()));
  }
}
