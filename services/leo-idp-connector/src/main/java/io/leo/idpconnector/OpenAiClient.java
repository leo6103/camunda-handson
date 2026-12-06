package io.leo.idpconnector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.camunda.connector.api.error.ConnectorException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/**
 * Chat Completions call to an OpenAI-compatible endpoint. logprobs are what lets the connector say how
 * sure the model was about each value; they are requested on every call.
 */
public class OpenAiClient {

  /** Token counts as OpenAI bills them: input (prompt) and output (completion) have different prices. */
  public record Reply(String content, JsonNode logprobs, int totalTokens, int inputTokens, int outputTokens) {}

  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  private final ObjectMapper json;
  private final Duration timeout;

  public OpenAiClient(ObjectMapper json, Duration timeout) {
    this.json = json;
    this.timeout = timeout;
  }

  /** @param file null for the text engine; for multimodal the document bytes with their content type */
  public Reply chat(String endpoint, Map<String, String> headers, String model, String system, String user, byte[] file, String contentType, String fileName) {
    ObjectNode body = json.createObjectNode();
    body.put("model", model);
    body.put("temperature", 0);
    body.put("logprobs", true);
    body.putObject("response_format").put("type", "json_object");
    ArrayNode messages = body.putArray("messages");
    messages.addObject().put("role", "system").put("content", system);
    ObjectNode userMsg = messages.addObject().put("role", "user");
    if (file == null) {
      userMsg.put("content", user);
    } else {
      ArrayNode parts = userMsg.putArray("content");
      parts.addObject().put("type", "text").put("text", user);
      String dataUrl = "data:" + contentType + ";base64," + Base64.getEncoder().encodeToString(file);
      if (contentType.startsWith("image/")) {
        parts.addObject().put("type", "image_url").putObject("image_url").put("url", dataUrl);
      } else {
        ObjectNode f = parts.addObject().put("type", "file").putObject("file");
        f.put("filename", fileName == null ? "document.pdf" : fileName).put("file_data", dataUrl);
      }
    }
    try {
      HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(endpoint.replaceAll("/+$", "") + "/chat/completions"))
          .timeout(timeout).header("content-type", "application/json");
      headers.forEach(rb::header);
      HttpResponse<String> res = http.send(rb.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
          HttpResponse.BodyHandlers.ofString());
      JsonNode tree = parse(res.body());
      if (res.statusCode() / 100 != 2) {
        String msg = tree != null ? tree.path("error").path("message").asText(res.body()) : res.body();
        // the message of the API, never the request: it carries the Authorization header's neighbours
        throw new ConnectorException("OPENAI_ERROR", "OpenAI answered " + res.statusCode() + ": " + truncate(msg, 500));
      }
      JsonNode choice = tree == null ? null : tree.path("choices").path(0);
      if (choice == null || choice.isMissingNode() || !choice.path("message").hasNonNull("content"))
        throw new ConnectorException("OPENAI_ERROR", "OpenAI answered without a message: " + truncate(res.body(), 300));
      JsonNode usage = tree.path("usage");
      return new Reply(choice.path("message").path("content").asText(), choice.path("logprobs"), usage.path("total_tokens").asInt(),
          usage.path("prompt_tokens").asInt(), usage.path("completion_tokens").asInt());
    } catch (IOException e) {
      throw new ConnectorException("OPENAI_UNREACHABLE", "Cannot call " + endpoint + ": " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ConnectorException("OPENAI_UNREACHABLE", "Interrupted while waiting for OpenAI", e);
    }
  }

  private JsonNode parse(String s) {
    try {
      return json.readTree(s);
    } catch (IOException e) {
      return null;
    }
  }

  private static String truncate(String s, int n) {
    return s.length() > n ? s.substring(0, n) + "..." : s;
  }
}
