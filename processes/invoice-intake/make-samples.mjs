// Writes the invoice-intake corpus: fake supplier documents in samples/ and corpus.json, the answer sheet (expected
// values for the "Supplier invoice" template, the route the minimal process must take, why).
// Zero dependencies: PDFs with Courier text, which PDFBox (the "Fast extract" engine) reads as plain text.
// All companies, numbers and bank details are invented. Run: node processes/invoice-intake/make-samples.mjs
//
// Two binary samples are not generated here (they need an image renderer): samples/globex-INV-1001-scan.pdf (the
// globex invoice as an image inside a PDF) and samples/globex-INV-1001-photo.png, made once on macOS with
//   sips -s format png --resampleWidth 1240 samples/globex-INV-1001.pdf --out samples/globex-INV-1001-photo.png
//   sips -s format pdf samples/globex-INV-1001-photo.png --out samples/globex-INV-1001-scan.pdf
import { writeFileSync, mkdirSync } from 'node:fs';

const esc = (s) => s.replace(/\\/g, '\\\\').replace(/\(/g, '\\(').replace(/\)/g, '\\)');

/** pages: [[ [size, x, y, text], ... ], ...] -> a PDF with one Courier font. */
function pdf(pages) {
  const n = pages.length;
  const objs = ['<< /Type /Catalog /Pages 2 0 R >>',
    `<< /Type /Pages /Kids [${pages.map((_, i) => `${4 + i * 2} 0 R`).join(' ')}] /Count ${n} >>`,
    '<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>'];
  pages.forEach((lines, i) => {
    const content = lines.map(([size, x, y, text]) => `BT /F1 ${size} Tf ${x} ${y} Td (${esc(text)}) Tj ET`).join('\n');
    objs.push(`<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R >> >> /Contents ${5 + i * 2} 0 R >>`);
    objs.push(`<< /Length ${Buffer.byteLength(content)} >>\nstream\n${content}\nendstream`);
  });
  let out = '%PDF-1.4\n';
  const offsets = objs.map((body, i) => {
    const at = Buffer.byteLength(out);
    out += `${i + 1} 0 obj\n${body}\nendobj\n`;
    return at;
  });
  const xref = Buffer.byteLength(out);
  out += `xref\n0 ${objs.length + 1}\n0000000000 65535 f \n${offsets.map((o) => `${String(o).padStart(10, '0')} 00000 n \n`).join('')}`;
  out += `trailer\n<< /Size ${objs.length + 1} /Root 1 0 R >>\nstartxref\n${xref}\n%%EOF\n`;
  return out;
}

const en = (n) => n.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 });

/** An invoice; returns the pages and the true values of the template's fields. */
function invoice(o) {
  const { supplier, address, number, date, po, lines, currency, vatRate = 0, discount = 0, title = 'INVOICE',
    numberLabel = 'Invoice No.', totalLabel = `TOTAL (${currency})`, fmt = en, billTo = 'Bill to: Order Operations Co., 99 Le Loi, District 1, HCMC',
    totalOnPage2 = false, footer = 'Payment terms: 30 days. Please quote the invoice number on payment.' } = o;
  const sub = lines.reduce((a, l) => a + l.qty * l.price, 0);
  const disc = Math.round(sub * discount * 100) / 100;
  const vat = Math.round((sub - disc) * vatRate * 100) / 100;
  const total = Math.round((sub - disc + vat) * 100) / 100;
  let y = 652;
  const head = [
    [20, 50, 790, supplier], [10, 50, 770, address],
    [16, 380, 790, title], [10, 380, 770, `${numberLabel}: ${number}`], [10, 380, 756, `Date: ${date}`],
    ...(po ? [[10, 380, 742, `PO: ${po}`]] : []),
    [11, 50, 710, billTo],
    [11, 50, 670, 'Description                         Qty    Unit price      Total'],
    ...lines.map((l) => [11, 50, (y -= 18) + 18, `${l.desc.padEnd(34)}${String(l.qty).padStart(4)}${fmt(l.price).padStart(14)}${fmt(l.qty * l.price).padStart(11)}`]),
  ];
  const totals = [
    [11, 300, 580, 'Subtotal:'.padEnd(30) + fmt(sub).padStart(14)],
    ...(discount ? [[11, 300, 562, `Discount ${discount * 100}%:`.padEnd(30) + ('-' + fmt(disc)).padStart(14)]] : []),
    [11, 300, discount ? 544 : 562, `VAT ${vatRate * 100}%:`.padEnd(30) + fmt(vat).padStart(14)],
    [12, 300, discount ? 526 : 544, `${totalLabel}:`.padEnd(30) + fmt(total).padStart(14)],
    [9, 50, 490, footer],
  ];
  const pages = totalOnPage2
    ? [[...head, [9, 50, 80, 'Continued on page 2']], [[11, 50, 790, `${supplier} - ${title} ${number} - page 2`], ...totals.map(([s, x, yy, t]) => [s, x, yy + 150, t])]]
    : [[...head, ...totals]];
  return { pages, values: { supplier, invoiceNumber: number, purchaseOrder: po ?? null, totalAmount: total, currency } };
}

/** Each document: what it tests, the true values, and the route the minimal process should take (null: no promise). */
const docs = [
  { file: 'acme-INV-2026-0412.pdf', tests: 'clean USD invoice, one page', route: 'ready', ...invoice({
    supplier: 'ACME Components Ltd.', address: '12 Industrial Road, District 7, Ho Chi Minh City', number: 'INV-2026-0412', date: '2026-11-28', po: 'PO-55120', currency: 'USD',
    lines: [{ desc: 'Brushless motor BL-200', qty: 20, price: 320 }, { desc: 'Motor controller MC-8', qty: 10, price: 480 }, { desc: 'Mounting kit MK-1', qty: 16, price: 80 }] }) },
  { file: 'globex-INV-1001.pdf', tests: 'clean USD invoice, short', route: 'ready', ...invoice({
    supplier: 'Globex Office Supplies', address: '4 Nguyen Hue, District 1, Ho Chi Minh City', number: 'INV-1001', date: '2026-11-30', po: 'PO-55201', currency: 'USD',
    lines: [{ desc: 'A4 paper, 80gsm (box of 5 reams)', qty: 12, price: 30 }, { desc: 'Toner cartridge TN-450', qty: 4, price: 70 }] }) },
  { file: 'soylent-SP-INV-88.pdf', tests: 'VAT 10%: the total is the amount with tax, not the subtotal', route: 'ready', ...invoice({
    supplier: 'Soylent Packaging JSC', address: '210 Vo Van Kiet, District 5, Ho Chi Minh City', number: 'SP-INV-88', date: '2026-12-01', po: 'PO-55233', currency: 'USD', vatRate: 0.1,
    lines: [{ desc: 'Carton box 40x30x30 (bundle of 50)', qty: 30, price: 45 }, { desc: 'Stretch film roll 500mm', qty: 40, price: 14 }] }) },
  { file: 'minhphat-MP-2026-117.pdf', tests: 'Vietnamese labels and a VND amount written 125.400.000 (dots as thousands separators)', route: null, ...invoice({
    supplier: 'Cong ty TNHH Minh Phat', address: '45 Ly Thuong Kiet, Hoan Kiem, Ha Noi', number: 'MP-2026-117', date: '2026-12-02', po: 'PO-55250', currency: 'VND',
    title: 'HOA DON GTGT', numberLabel: 'So hoa don', totalLabel: 'Tong cong thanh toan (VND)', billTo: 'Nguoi mua: Order Operations Co., 99 Le Loi, Quan 1, TP HCM',
    fmt: (n) => Math.round(n).toLocaleString('de-DE'), vatRate: 0.1,
    lines: [{ desc: 'Ban lam viec go soi 1m4', qty: 20, price: 3200000 }, { desc: 'Ghe xoay luoi', qty: 20, price: 2500000 }] }) },
  { file: 'bluth-BC-7731.pdf', tests: 'EUR, two pages: the total is on page 2 (evidence must say page 2)', route: 'ready', ...invoice({
    supplier: 'Bluth Company GmbH', address: 'Hafenstrasse 12, 20457 Hamburg, Germany', number: 'BC-7731', date: '2026-12-03', po: 'PO-55260', currency: 'EUR', vatRate: 0.19, totalOnPage2: true,
    lines: [{ desc: 'Frozen banana stand kit', qty: 2, price: 1850 }, { desc: 'Shipping, sea freight', qty: 1, price: 640 }] }) },
  { file: 'wonka-WI-3300.pdf', tests: 'no purchase order: an optional field is empty, the document is still fine', route: 'ready', ...invoice({
    supplier: 'Wonka Industries', address: '7 Hai Ba Trung, District 3, Ho Chi Minh City', number: 'WI-3300', date: '2026-12-03', currency: 'USD',
    lines: [{ desc: 'Office snacks, December', qty: 1, price: 380 }] }) },
  { file: 'initrode-IN-5521.pdf', tests: 'a 5% discount: the amount due is after the discount', route: null, ...invoice({
    supplier: 'Initrode Systems', address: '88 Cong Hoa, Tan Binh, Ho Chi Minh City', number: 'IN-5521', date: '2026-12-04', po: 'PO-55271', currency: 'USD', discount: 0.05,
    totalLabel: 'AMOUNT DUE (USD)', lines: [{ desc: 'Laptop 14", 16GB', qty: 5, price: 980 }, { desc: 'Docking station', qty: 5, price: 140 }] }) },
  { file: 'stark-SIS-9001.pdf', tests: 'a large amount (over the legacy ERP\'s 50,000 limit): fine to extract, the future RPA step will be refused', route: 'ready', ...invoice({
    supplier: 'Stark Industrial Supply', address: '1 Tan Thuan EPZ, District 7, Ho Chi Minh City', number: 'SIS-9001', date: '2026-12-03', po: 'PO-55300', currency: 'USD',
    lines: [{ desc: 'CNC spindle assembly SP-40', qty: 3, price: 18400 }, { desc: 'Installation and calibration', qty: 1, price: 9600 }] }) },
  { file: 'tyrell-TC-0815-jpy.pdf', tests: 'currency JPY: not an allowed value (USD, EUR, VND)', route: 'check', reasons: { currency: 'NOT_ALLOWED_VALUE' }, ...invoice({
    supplier: 'Tyrell Corporation KK', address: '2-1 Shibaura, Minato-ku, Tokyo', number: 'TC-0815', date: '2026-12-04', po: 'PO-55280', currency: 'JPY',
    lines: [{ desc: 'Replacement optics module', qty: 4, price: 86000 }] }) },
  { file: 'cyberdyne-7781.pdf', tests: 'invoice number "#7781" breaks the pattern of invoice numbers', route: 'check', reasons: { invoiceNumber: 'PATTERN_MISMATCH' }, ...invoice({
    supplier: 'Cyberdyne Systems', address: '18 Nguyen Van Linh, District 7, Ho Chi Minh City', number: '#7781', date: '2026-12-04', po: 'PO-55290', currency: 'USD',
    lines: [{ desc: 'Servo motor T-800', qty: 2, price: 1200 }] }) },
];
const deliveryNote = { file: 'hooli-delivery-note-DN-552.pdf', tests: 'not an invoice: no invoice number, no total (required fields missing)', route: 'check',
  reasons: { invoiceNumber: 'REQUIRED_MISSING', totalAmount: 'REQUIRED_MISSING' },
  pages: [[
    [20, 50, 790, 'Hooli Hardware Trading'], [10, 50, 770, '17 Pham Van Dong, Thu Duc, Ho Chi Minh City'],
    [16, 380, 790, 'DELIVERY NOTE'], [10, 380, 770, 'Delivery note: DN-552'], [10, 380, 756, 'Delivered: 2026-12-03'],
    [11, 50, 710, 'Deliver to: Order Operations Co., warehouse gate 2'],
    [11, 50, 670, 'Item                                Qty   Unit'],
    [11, 50, 652, 'Cable tray 2m galvanised             40   pcs'],
    [11, 50, 634, 'Cable tie 300mm (pack of 100)        25   pack'],
    [11, 50, 600, 'Received in good condition: ______________________'],
    [9, 50, 560, 'This is not a tax invoice. The invoice follows separately.'],
  ]], values: { supplier: 'Hooli Hardware Trading', invoiceNumber: null, purchaseOrder: null, totalAmount: null, currency: null } };

const dir = new URL('./samples/', import.meta.url);
mkdirSync(dir, { recursive: true });
const entries = [];
for (const d of [...docs, deliveryNote]) {
  writeFileSync(new URL(d.file, dir), pdf(d.pages));
  entries.push({ file: d.file, contentType: 'application/pdf', tests: d.tests, expected: d.values, route: d.route, reasons: d.reasons ?? {}, error: null, testCase: true });
}
// A scan that arrived broken: a PDF header and then garbage.
writeFileSync(new URL('vandelay-corrupt-scan.pdf', dir), '%PDF-1.4\n' + 'x'.repeat(64) + '\n%%EOF\n');
const globex = docs.find((d) => d.file.startsWith('globex')).values;
entries.push(
  { file: 'globex-INV-1001-scan.pdf', contentType: 'application/pdf', tests: 'a scan (image only, no text layer): Fast extract cannot read it, Multimodal can', expected: globex, route: 'failed', error: 'NO_TEXT_LAYER', reasons: {}, testCase: false },
  { file: 'globex-INV-1001-photo.png', contentType: 'image/png', tests: 'a photo: Fast extract reads PDFs only, Multimodal reads it', expected: globex, route: 'failed', error: 'UNSUPPORTED_DOCUMENT', reasons: {}, testCase: false },
  { file: 'vandelay-corrupt-scan.pdf', contentType: 'application/pdf', tests: '80 bytes of junk with a PDF header', expected: null, route: 'failed', error: 'PDF_UNREADABLE', reasons: {}, testCase: false },
);
writeFileSync(new URL('./corpus.json', import.meta.url), JSON.stringify({
  description: 'Answer sheet of samples/: expected values for the Supplier invoice template (template.json), the route of the minimal process (ready = Data ready, check = Needs a check, failed = Extraction failed, null = no promise: a hard case to look at in Validate), the flag reasons and the connector error. testCase: uploaded with its expected values as a test case by seed.mjs.',
  documents: entries,
}, null, 2) + '\n');
console.log(`wrote ${entries.length} entries to corpus.json and the PDFs to samples/`);
