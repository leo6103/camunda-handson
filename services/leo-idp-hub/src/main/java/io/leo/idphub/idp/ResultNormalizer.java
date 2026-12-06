package io.leo.idphub.idp;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Types the model's raw answer exactly like the FEEL in {@link TemplateGenerator#resultExpression}
 * does at run time (TemplateFeelTest checks both against the same inputs), and compares a result
 * with a test case's expected values.
 */
public final class ResultNormalizer {
  private ResultNormalizer() {}

  public record Normalized(Map<String, Object> data, List<String> missingRequired) {}

  public static Normalized normalize(List<Field> fields, JsonNode extractedFields) {
    Map<String, Object> data = new LinkedHashMap<>();
    List<String> missing = new ArrayList<>();
    for (Field f : fields) {
      JsonNode raw = extractedFields == null ? null : extractedFields.get(f.name);
      Object v = value(f.type, raw);
      data.put(f.name, v);
      if (f.required && v == null) missing.add(f.name);
    }
    return new Normalized(data, missing);
  }

  /**
   * Fields a person should look at: a value exists and either the model's lowest token probability inside it
   * is below the threshold or its quote is not in the document. Same rule as the template's FEEL.
   */
  public static List<String> lowConfidence(List<Field> fields, Map<String, Object> data, JsonNode details, double threshold) {
    List<String> out = new ArrayList<>();
    for (Field f : fields) {
      JsonNode d = details == null ? null : details.get(f.name);
      if (data.get(f.name) == null || d == null || d.isNull()) continue;
      JsonNode conf = d.path("confidence");
      boolean unsure = conf.isNumber() && conf.asDouble() < threshold;
      boolean ungrounded = d.path("grounded").isBoolean() && !d.path("grounded").asBoolean();
      if (unsure || ungrounded) out.add(f.name);
    }
    return out;
  }

  static Object value(FieldType type, JsonNode x) {
    if (x == null || x.isNull()) return null;
    String s = x.isTextual() ? x.textValue().strip() : x.toString().strip();
    return switch (type) {
      case STRING -> s.isEmpty() ? null : s;
      case NUMBER -> {
        if (x.isNumber()) yield x.decimalValue();
        String digits = s.replaceAll("[^0-9.-]", "");
        try {
          yield digits.isEmpty() ? null : new BigDecimal(digits);
        } catch (NumberFormatException e) {
          yield null;
        }
      }
      case DATE -> {
        if (!s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) yield null;
        try {
          LocalDate.parse(s);
          yield s;
        } catch (Exception e) {
          yield null;
        }
      }
      case BOOLEAN -> {
        if (x.isBoolean()) yield x.booleanValue();
        String l = s.toLowerCase(Locale.ROOT);
        yield l.equals("true") || l.equals("yes") ? Boolean.TRUE : l.equals("false") || l.equals("no") ? Boolean.FALSE : null;
      }
    };
  }

  /** Expected values are typed with the same rules, so "12,480.00" matches 12480 and "Yes" matches true. */
  public static boolean matches(FieldType type, Object actual, JsonNode expected) {
    Object e = value(type, expected);
    if (actual == null || e == null) return actual == null && e == null;
    return switch (type) {
      case NUMBER -> ((BigDecimal) actual).compareTo((BigDecimal) e) == 0;
      case STRING -> ((String) actual).equalsIgnoreCase((String) e);
      default -> Objects.equals(actual, e);
    };
  }
}
