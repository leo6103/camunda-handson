// Preview data. Nothing here is fetched: the studio is UI-only until the backend lands.
// Shapes follow the open idp-extraction connector (upstream/connectors/connectors/idp-extraction):
// a field is a taxonomy item {name, prompt}; the published artifact is an element template whose
// task type is io.camunda:idp-extraction-connector-template:1.

export const project = {
  id: 'invoice-extraction',
  name: 'Supplier invoice extraction',
  description: 'Pull header fields and totals out of supplier invoices (PDF) for the three-way match.',
  workspace: 'Order Operations',
  environment: 'camunda-platform',
  status: 'Draft',
  version: 0,
};

export const providers = [
  { id: 'openai-compatible', label: 'OpenAI-compatible endpoint', hint: 'Any /v1/chat/completions API: OpenAI, Azure OpenAI, a local vLLM or Ollama.', fields: ['Base URL', 'Model', 'API key secret'] },
  { id: 'aws', label: 'AWS (Textract + Bedrock)', hint: 'Textract for OCR, a Bedrock model for field extraction. Needs an S3 bucket.', fields: ['Region', 'S3 bucket', 'Bedrock model', 'Access key secret'] },
  { id: 'azure', label: 'Azure (Document Intelligence + AI Foundry)', hint: 'Document Intelligence for layout, AI Foundry for extraction.', fields: ['Endpoint', 'Model deployment', 'API key secret'] },
  { id: 'gcp', label: 'GCP (Document AI + Vertex)', hint: 'Document AI processor plus a Vertex AI model.', fields: ['Project ID', 'Region', 'Processor ID', 'Service account secret'] },
];

export const fieldTypes = ['string', 'number', 'date', 'currency', 'list'];

export const fields = [
  { id: 'f1', name: 'invoiceNumber', type: 'string', prompt: 'The invoice number, usually labelled "Invoice No." or "Số hóa đơn".', required: true },
  { id: 'f2', name: 'invoiceDate', type: 'date', prompt: 'Issue date of the invoice, ISO 8601 (YYYY-MM-DD).', required: true },
  { id: 'f3', name: 'supplierName', type: 'string', prompt: 'Legal name of the supplier issuing the invoice.', required: true },
  { id: 'f4', name: 'supplierTaxId', type: 'string', prompt: 'Supplier tax identification number (MST / VAT ID).', required: false },
  { id: 'f5', name: 'purchaseOrder', type: 'string', prompt: 'Purchase order number referenced on the invoice, if any.', required: false },
  { id: 'f6', name: 'currency', type: 'currency', prompt: 'ISO 4217 currency code of the totals.', required: true },
  { id: 'f7', name: 'totalAmount', type: 'number', prompt: 'Grand total including tax, as a number without separators.', required: true },
  { id: 'f8', name: 'lineItems', type: 'list', prompt: 'Each line: description, quantity, unit price, line total.', required: false },
];

export const documents = [
  { id: 'd1', name: 'acme-INV-2026-0412.pdf', pages: 1, size: '84 KB', kind: 'digital PDF', uploaded: '2026-12-04' },
  { id: 'd2', name: 'globex-1187-scan.pdf', pages: 2, size: '1.2 MB', kind: 'scanned', uploaded: '2026-12-04' },
  { id: 'd3', name: 'initech-hoadon-0099.pdf', pages: 1, size: '212 KB', kind: 'digital PDF', uploaded: '2026-12-04' },
];

// What an extraction run would return for d1 (shown greyed out: preview, not a real run).
export const sampleExtraction = {
  invoiceNumber: { value: 'INV-2026-0412', confidence: 0.98 },
  invoiceDate: { value: '2026-11-28', confidence: 0.95 },
  supplierName: { value: 'ACME Components Ltd.', confidence: 0.97 },
  supplierTaxId: { value: '0312345678', confidence: 0.81 },
  purchaseOrder: { value: 'PO-55120', confidence: 0.74 },
  currency: { value: 'USD', confidence: 0.99 },
  totalAmount: { value: '12480.00', confidence: 0.93 },
  lineItems: { value: '3 lines', confidence: 0.66 },
};

export const evaluation = [
  { id: 'e1', document: 'acme-INV-2026-0412.pdf', expected: 8, matched: 7, status: 'Caution' },
  { id: 'e2', document: 'globex-1187-scan.pdf', expected: 8, matched: 5, status: 'Fail' },
  { id: 'e3', document: 'initech-hoadon-0099.pdf', expected: 8, matched: 8, status: 'Pass' },
];

export function buildElementTemplate(proj, flds, providerId) {
  return {
    $schema: 'https://unpkg.com/@camunda/zeebe-element-templates-json-schema/resources/schema.json',
    name: `IDP: ${proj.name}`,
    id: `io.leo6103.idp.${proj.id}`,
    version: proj.version + 1,
    description: proj.description,
    appliesTo: ['bpmn:Task'],
    elementType: { value: 'bpmn:ServiceTask' },
    engines: { camunda: '^8.10' },
    groups: [
      { id: 'input', label: 'Document' },
      { id: 'output', label: 'Output mapping' },
    ],
    properties: [
      { type: 'Hidden', value: 'io.camunda:idp-extraction-connector-template:1', binding: { type: 'zeebe:taskDefinition', property: 'type' } },
      { type: 'Hidden', value: providerId, binding: { type: 'zeebe:input', name: 'baseRequest.type' } },
      { type: 'Hidden', value: 'structured', binding: { type: 'zeebe:input', name: 'input.extractionType' } },
      {
        type: 'Hidden',
        value: JSON.stringify(flds.map((f) => ({ name: f.name, prompt: f.prompt }))),
        binding: { type: 'zeebe:input', name: 'input.taxonomyItems' },
      },
      { label: 'Document', group: 'input', type: 'String', feel: 'required', binding: { type: 'zeebe:input', name: 'input.document' }, constraints: { notEmpty: true } },
      { label: 'Result variable', group: 'output', type: 'String', value: 'invoice', binding: { type: 'zeebe:taskHeader', key: 'resultVariable' } },
    ],
  };
}
