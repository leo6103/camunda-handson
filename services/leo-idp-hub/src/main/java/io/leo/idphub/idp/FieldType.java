package io.leo.idphub.idp;

/**
 * Field types the hub enforces on top of the free-text prompt (Hub's IDP has name + prompt only).
 * The connector tells the model the type; the normaliser and the generated FEEL coerce the answer to it,
 * and anything that does not fit becomes null.
 */
public enum FieldType {
  STRING,
  NUMBER,
  DATE,
  BOOLEAN
}
