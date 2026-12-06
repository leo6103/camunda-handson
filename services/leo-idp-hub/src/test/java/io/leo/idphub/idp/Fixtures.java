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
