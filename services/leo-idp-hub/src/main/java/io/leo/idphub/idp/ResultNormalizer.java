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
import java.util.regex.Pattern;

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

  // ---- rules and per-field validation status ------------------------------------------------

  public static final String REQUIRED_MISSING = "REQUIRED_MISSING";
  public static final String LOW_CONFIDENCE = "LOW_CONFIDENCE";
  public static final String QUOTE_NOT_FOUND = "QUOTE_NOT_FOUND";
  public static final String PATTERN_MISMATCH = "PATTERN_MISMATCH";
  public static final String NOT_ALLOWED_VALUE = "NOT_ALLOWED_VALUE";

  /**
   * One field's verdict. status OK: a value that passed every check. EMPTY: no value and none was required, so
   * nothing to look at. REVIEW: a person should look, and the reasons say why (one or more of the constants above).
   */
  public record FieldValidation(String status, List<String> reasons) {}

  static boolean patternMismatch(Field f, String s) {
    return f.pattern != null && !f.pattern.isBlank() && !Pattern.compile(f.pattern).matcher(s).find();
  }

  static boolean notAllowed(Field f, String s) {
    List<String> allowed = f.allowed();
    return !allowed.isEmpty() && allowed.stream().noneMatch(a -> a.toLowerCase(Locale.ROOT).equals(s.toLowerCase(Locale.ROOT)));
  }

  /** Fields whose value breaks the field's own rules (regex, allowed values). Same rule as the template's FEEL. */
  public static List<String> invalid(List<Field> fields, Map<String, Object> data) {
    List<String> out = new ArrayList<>();
    for (Field f : fields) {
      if (!f.hasRules() || !(data.get(f.name) instanceof String s)) continue;
      if (patternMismatch(f, s) || notAllowed(f, s)) out.add(f.name);
    }
    return out;
  }

  /** The verdict per field: every check the hub knows, with the reason, in field order. */
  public static Map<String, FieldValidation> validation(List<Field> fields, Map<String, Object> data, JsonNode details, double threshold) {
    Map<String, FieldValidation> out = new LinkedHashMap<>();
    for (Field f : fields) {
      Object v = data.get(f.name);
      List<String> reasons = new ArrayList<>();
      if (v == null) {
        if (f.required) reasons.add(REQUIRED_MISSING);
      } else {
        JsonNode d = details == null ? null : details.get(f.name);
        if (d != null && !d.isNull()) {
          if (d.path("confidence").isNumber() && d.path("confidence").asDouble() < threshold) reasons.add(LOW_CONFIDENCE);
          if (d.path("grounded").isBoolean() && !d.path("grounded").asBoolean()) reasons.add(QUOTE_NOT_FOUND);
        }
        if (v instanceof String s && f.hasRules()) {
          if (patternMismatch(f, s)) reasons.add(PATTERN_MISMATCH);
          if (notAllowed(f, s)) reasons.add(NOT_ALLOWED_VALUE);
        }
      }
      out.put(f.name, new FieldValidation(!reasons.isEmpty() ? "REVIEW" : v == null ? "EMPTY" : "OK", reasons));
    }
    return out;
  }

  public static boolean needsReview(Map<String, FieldValidation> validation) {
    return validation.values().stream().anyMatch(v -> "REVIEW".equals(v.status()));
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
