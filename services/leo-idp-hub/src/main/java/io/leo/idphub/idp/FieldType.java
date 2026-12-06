package io.leo.idphub.idp;

/**
 * Field types the hub enforces on top of the free-text prompt (Hub's IDP has name + prompt only).
 * The hint is appended to the prompt sent to the model; the normaliser and the generated FEEL coerce
 * the answer to the type, and anything that does not fit becomes null.
 */
public enum FieldType {
  STRING(""),
  NUMBER(" Answer with a number only: no currency, no thousands separators, '.' as decimal separator."),
  DATE(" Answer with the date in ISO 8601 format YYYY-MM-DD."),
  BOOLEAN(" Answer with true or false.");

  public final String promptHint;

  FieldType(String promptHint) {
    this.promptHint = promptHint;
  }
}
