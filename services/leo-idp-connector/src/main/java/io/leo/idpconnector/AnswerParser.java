package io.leo.idpconnector;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.camunda.connector.api.error.ConnectorException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the model's JSON answer and, for each field, finds the tokens that spelled its "value" in the
 * logprobs to derive how sure the model was. Positions are matched in UTF-8 bytes (tokens carry bytes),
 * so multi-byte characters do not shift the mapping.
 */
public final class AnswerParser {
  private AnswerParser() {}

  public record Raw(JsonNode value, Integer page, String quote, Double minProbability, Double averageProbability) {}

  private record Token(int from, int to, double logprob) {}

  public static Map<String, Raw> parse(ObjectMapper json, String content, JsonNode logprobs) {
    List<Token> tokens = tokens(logprobs);
    Map<String, Raw> out = new LinkedHashMap<>();
    try (JsonParser p = new JsonFactory(json).createParser(content)) {
      if (p.nextToken() != JsonToken.START_OBJECT) throw notJson(content);
      boolean found = false;
      while (p.nextToken() == JsonToken.FIELD_NAME) {
        String key = p.currentName();
        p.nextToken();
        if (!key.equals("fields") || p.currentToken() != JsonToken.START_OBJECT) { p.skipChildren(); continue; }
        found = true;
        while (p.nextToken() == JsonToken.FIELD_NAME) {
          String name = p.currentName();
          p.nextToken();
          if (p.currentToken() != JsonToken.START_OBJECT) { p.skipChildren(); out.put(name, new Raw(null, null, null, null, null)); continue; }
          JsonNode value = null;
          Integer page = null;
          String quote = null;
          Double min = null, avg = null;
          while (p.nextToken() == JsonToken.FIELD_NAME) {
            String attr = p.currentName();
            p.nextToken();
            switch (attr) {
              case "value" -> {
                int from = (int) p.currentTokenLocation().getCharOffset();
                value = json.readTree(p);
                int to = (int) p.currentLocation().getCharOffset();
                double[] stats = probabilities(tokens, byteOffset(content, from), byteOffset(content, to));
                if (stats != null) { min = stats[0]; avg = stats[1]; }
              }
              case "page" -> { JsonNode n = json.readTree(p); page = n.canConvertToInt() && n.asInt() > 0 ? n.asInt() : null; }
              case "quote" -> { JsonNode n = json.readTree(p); quote = n.isNull() ? null : n.asText(); }
              default -> p.skipChildren();
            }
          }
          out.put(name, new Raw(value, page, quote, min, avg));
        }
      }
      if (!found) throw notJson(content);
    } catch (IOException e) {
      throw notJson(content);
    }
    return out;
  }

  private static ConnectorException notJson(String content) {
    String head = content.length() > 200 ? content.substring(0, 200) + "..." : content;
    return new ConnectorException("MODEL_ANSWER_INVALID", "The model did not answer with {\"fields\": {...}}: " + head);
  }

  private static List<Token> tokens(JsonNode logprobs) {
    List<Token> out = new ArrayList<>();
    int pos = 0;
    for (JsonNode t : logprobs == null ? List.<JsonNode>of() : logprobs.path("content")) {
      int len;
      if (t.path("bytes").isArray()) len = t.path("bytes").size();
      else len = t.path("token").asText().getBytes(StandardCharsets.UTF_8).length;
      out.add(new Token(pos, pos + len, t.path("logprob").asDouble(0)));
      pos += len;
    }
    return out;
  }

  private static int byteOffset(String s, int charOffset) {
    return s.substring(0, Math.min(charOffset, s.length())).getBytes(StandardCharsets.UTF_8).length;
  }

  /** min and geometric-mean probability over the tokens that overlap [from, to); null when there are no logprobs. */
  private static double[] probabilities(List<Token> tokens, int from, int to) {
    double min = 1, sum = 0;
    int n = 0;
    for (Token t : tokens) {
      if (t.to() <= from || t.from() >= to) continue;
      double prob = Math.exp(t.logprob());
      min = Math.min(min, prob);
      sum += t.logprob();
      n++;
    }
    return n == 0 ? null : new double[] {round(min), round(Math.exp(sum / n))};
  }

  static double round(double d) {
    return Math.round(d * 10000d) / 10000d;
  }
}
