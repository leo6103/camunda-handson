// Writes the fake supplier documents used by run-demo.mjs into samples/. Zero dependencies:
// a one-page PDF with Courier text, which PDFBox (the "Fast extract" engine) reads as plain text.
// All companies, numbers and bank details are invented.
import { writeFileSync, mkdirSync } from 'node:fs';

const esc = (s) => s.replace(/\\/g, '\\\\').replace(/\(/g, '\\(').replace(/\)/g, '\\)');

function pdf(lines) {
  const content = lines.map(([size, x, y, text]) => `BT /F1 ${size} Tf ${x} ${y} Td (${esc(text)}) Tj ET`).join('\n');
  const objs = [
    '<< /Type /Catalog /Pages 2 0 R >>',
    '<< /Type /Pages /Kids [3 0 R] /Count 1 >>',
    '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>',
    '<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>',
    `<< /Length ${Buffer.byteLength(content)} >>\nstream\n${content}\nendstream`,
  ];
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

function invoice({ supplier, address, taxId, number, date, po, lines, currency, vatRate = 0 }) {
  const sub = lines.reduce((a, l) => a + l.qty * l.price, 0);
  const vat = Math.round(sub * vatRate * 100) / 100;
  const fmt = (n) => n.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  let y = 650;
  return [
    [20, 50, 790, supplier], [10, 50, 770, address], [10, 50, 756, `Tax ID: ${taxId}`],
    [16, 400, 790, 'INVOICE'], [10, 400, 770, `Invoice No.: ${number}`], [10, 400, 756, `Date: ${date}`],
    ...(po ? [[10, 400, 742, `PO: ${po}`]] : []),
    [11, 50, 710, 'Bill to: Order Operations Co., 99 Le Loi, District 1, HCMC'],
    [11, 50, 670, 'Description                         Qty    Unit price      Total'],
    ...lines.map((l) => [11, 50, (y -= 18) + 18, `${l.desc.padEnd(34)}${String(l.qty).padStart(4)}${fmt(l.price).padStart(14)}${fmt(l.qty * l.price).padStart(11)}`]),
    [11, 300, 580, `Subtotal (${currency}):`.padEnd(30) + fmt(sub).padStart(10)],
    [11, 300, 562, `VAT ${vatRate * 100}%:`.padEnd(30) + fmt(vat).padStart(10)],
    [12, 300, 544, `TOTAL (${currency}):`.padEnd(30) + fmt(sub + vat).padStart(10)],
    [9, 50, 500, 'Payment terms: 30 days. Please quote the invoice number on payment.'],
  ];
}

const docs = {
  'globex-INV-1001.pdf': invoice({
    supplier: 'Globex Office Supplies', address: '4 Nguyen Hue, District 1, Ho Chi Minh City', taxId: '0309988776',
    number: 'INV-1001', date: '2026-11-30', po: 'PO-55201', currency: 'USD',
    lines: [{ desc: 'A4 paper, 80gsm (box of 5 reams)', qty: 12, price: 30 }, { desc: 'Toner cartridge TN-450', qty: 4, price: 70 }],
  }),
  'acme-INV-2026-0412.pdf': invoice({
    supplier: 'ACME Components Ltd.', address: '12 Industrial Road, District 7, Ho Chi Minh City', taxId: '0312345678',
    number: 'INV-2026-0412', date: '2026-11-28', po: 'PO-55120', currency: 'USD',
    lines: [{ desc: 'Brushless motor BL-200', qty: 20, price: 320 }, { desc: 'Motor controller MC-8', qty: 10, price: 480 }, { desc: 'Mounting kit MK-1', qty: 16, price: 80 }],
  }),
  'soylent-INV-88.pdf': invoice({
    supplier: 'Soylent Packaging JSC', address: '210 Vo Van Kiet, District 5, Ho Chi Minh City', taxId: '0315566778',
    number: 'SP-INV-88', date: '2026-12-01', po: 'PO-55233', currency: 'USD', vatRate: 0.1,
    lines: [{ desc: 'Carton box 40x30x30 (bundle of 50)', qty: 30, price: 45 }, { desc: 'Stretch film roll 500mm', qty: 40, price: 14 }],
  }),
  'initech-HD-0099.pdf': invoice({
    supplier: 'Initech Software Services', address: '88 Cong Hoa, Tan Binh, Ho Chi Minh City', taxId: '0317788990',
    number: 'HD-0099', date: '2026-12-02', po: 'PO-55190', currency: 'USD',
    lines: [{ desc: 'TPS report automation, November', qty: 1, price: 4250 }],
  }),
  'umbrella-UMB-3307.pdf': invoice({
    supplier: 'Umbrella Logistics Co.', address: '3 Tran Hung Dao, District 1, Ho Chi Minh City', taxId: '0311122334',
    number: 'UMB-3307', date: '2026-12-02', po: 'PO-55170', currency: 'USD',
    lines: [{ desc: 'Inland freight HCMC - Binh Duong', qty: 6, price: 450 }, { desc: 'Waiting time surcharge', qty: 4, price: 150 }],
  }),
  // Above the legacy ERP's 50,000 signing limit: approved in Camunda, refused by the ERP.
  'stark-INV-9001.pdf': invoice({
    supplier: 'Stark Industrial Supply', address: '1 Tan Thuan EPZ, District 7, Ho Chi Minh City', taxId: '0318899001',
    number: 'SIS-9001', date: '2026-12-03', po: 'PO-55300', currency: 'USD',
    lines: [{ desc: 'CNC spindle assembly SP-40', qty: 3, price: 18400 }, { desc: 'Installation and calibration', qty: 1, price: 9600 }],
  }),
  // Not an invoice: no invoice number, no total. The extraction comes back incomplete and a person fills it in.
  'hooli-delivery-note-DN-552.pdf': [
    [20, 50, 790, 'Hooli Hardware Trading'], [10, 50, 770, '17 Pham Van Dong, Thu Duc, Ho Chi Minh City'],
    [16, 380, 790, 'DELIVERY NOTE'], [10, 380, 770, 'Delivery note: DN-552'], [10, 380, 756, 'Delivered: 2026-12-03'],
    [11, 50, 710, 'Deliver to: Order Operations Co., warehouse gate 2'],
    [11, 50, 670, 'Item                                Qty   Unit'],
    [11, 50, 652, 'Cable tray 2m galvanised             40   pcs'],
    [11, 50, 634, 'Cable tie 300mm (pack of 100)        25   pack'],
    [11, 50, 600, 'Received in good condition: ______________________'],
    [9, 50, 560, 'This is not a tax invoice. The invoice follows separately.'],
  ],
};

const dir = new URL('./samples/', import.meta.url);
mkdirSync(dir, { recursive: true });
for (const [name, lines] of Object.entries(docs)) {
  writeFileSync(new URL(name, dir), pdf(lines));
  console.log('wrote samples/' + name);
}
// A scan that arrived broken: a PDF header and then garbage. PDFBox cannot parse it, the connector
// fails, and the error boundary sends the invoice to a person.
writeFileSync(new URL('vandelay-corrupt-scan.pdf', dir), '%PDF-1.4\n' + 'x'.repeat(64) + '\n%%EOF\n');
console.log('wrote samples/vandelay-corrupt-scan.pdf');
