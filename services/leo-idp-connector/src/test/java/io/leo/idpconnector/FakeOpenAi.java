package io.leo.idpconnector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** A local stand-in for POST /v1/chat/completions that records what it receives. */
final class FakeOpenAi implements AutoCloseable {
  static final ObjectMapper JSON = new ObjectMapper();

  final HttpServer server;
  final List<JsonNode> requests = new ArrayList<>();
  final List<Map<String, String>> requestHeaders = new ArrayList<>();
  volatile int status = 200;
  volatile String body;

  FakeOpenAi() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/v1/chat/completions", ex -> {
      requests.add(JSON.readTree(ex.getRequestBody().readAllBytes()));
      requestHeaders.add(Map.of("authorization", String.valueOf(ex.getRequestHeaders().getFirst("Authorization"))));
      byte[] out = body.getBytes(StandardCharsets.UTF_8);
      ex.getResponseHeaders().add("content-type", "application/json");
      ex.sendResponseHeaders(status, out.length);
      ex.getResponseBody().write(out);
      ex.close();
    });
    server.start();
  }

  String endpoint() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
  }

  /** Answer with {@code content}; tokens are chunks of {@code chunk} bytes, those overlapping {@code lowText} get probability {@code lowProb}. */
  FakeOpenAi answer(String content, String lowText, double lowProb, int chunk) throws Exception {
    byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
    int lowFrom = lowText == null ? -1 : content.substring(0, Math.max(0, content.indexOf(lowText))).getBytes(StandardCharsets.UTF_8).length;
    int lowTo = lowText == null ? -1 : lowFrom + lowText.getBytes(StandardCharsets.UTF_8).length;
    ArrayNode tokens = JSON.createArrayNode();
    for (int i = 0; i < bytes.length; i += chunk) {
      int end = Math.min(bytes.length, i + chunk);
      ObjectNode t = tokens.addObject();
      t.put("token", new String(bytes, i, end - i, StandardCharsets.UTF_8));
      boolean low = lowFrom >= 0 && end > lowFrom && i < lowTo;
      t.put("logprob", low ? Math.log(lowProb) : -0.00001);
      ArrayNode b = t.putArray("bytes");
      for (int j = i; j < end; j++) b.add(bytes[j] & 0xff);
    }
    ObjectNode root = JSON.createObjectNode();
    ObjectNode choice = root.putArray("choices").addObject();
    choice.putObject("message").put("role", "assistant").put("content", content);
    choice.putObject("logprobs").set("content", tokens);
    root.putObject("usage").put("total_tokens", 321).put("prompt_tokens", 300).put("completion_tokens", 21);
    this.status = 200;
    this.body = JSON.writeValueAsString(root);
    return this;
  }

  FakeOpenAi fail(int status, String message) throws Exception {
    this.status = status;
    this.body = JSON.writeValueAsString(Map.of("error", Map.of("message", message, "type", "invalid_request_error")));
    return this;
  }

  FakeOpenAi raw(String text) throws Exception {
    this.status = 200;
    this.body = JSON.writeValueAsString(Map.of("choices", List.of(Map.of("message", Map.of("content", text))), "usage", Map.of("total_tokens", 5)));
    return this;
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
