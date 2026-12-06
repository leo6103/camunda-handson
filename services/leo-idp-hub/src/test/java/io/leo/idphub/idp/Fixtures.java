package io.leo.idphub.idp;

import java.util.UUID;

final class Fixtures {
  private Fixtures() {}

  static Field field(String name, FieldType type, boolean required) {
    Field f = new Field();
    f.name = name;
    f.type = type;
    f.prompt = "The " + name + " of the invoice.";
    f.required = required;
    return f;
  }

  /** String fields with rules: a reference that must look like INV-123 and a status from a short list. */
  static Project ruledProject() {
    Project p = invoiceProject();
    p.fields.clear();
    Field ref = field("reference", FieldType.STRING, true);
    ref.pattern = "^INV-[0-9]+$";
    Field status = field("status", FieldType.STRING, false);
    status.allowedValues = "[\"Paid\",\"Unpaid\"]";
    p.fields.add(ref);
    p.fields.add(status);
    p.fields.add(field("note", FieldType.STRING, false));
    p.fields.add(field("total", FieldType.NUMBER, false));
    return p;
  }

  static Project invoiceProject() {
    Project p = new Project();
    p.id = UUID.fromString("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0");
    p.name = "Supplier invoices (test)";
    p.description = "Header fields";
    p.modelId = "gpt-4.1";
    p.extractorType = "pdfBox";
    p.fields.add(field("invoiceNumber", FieldType.STRING, true));
    p.fields.add(field("totalAmount", FieldType.NUMBER, true));
    p.fields.add(field("invoiceDate", FieldType.DATE, false));
    p.fields.add(field("vatIncluded", FieldType.BOOLEAN, false));
    return p;
  }
}
