// End-to-end test against a running leo-idp-hub, real Keycloak, real Camunda cluster, real OpenAI.
// Zero dependencies (Node 22). Exits non-zero on the first failed assertion.
//
//   set -a; . .creds/.env.platform; . .creds/.env.cf-access.camunda-agent; set +a
//   node services/leo-idp-hub/e2e/e2e.mjs
//
// Auth: a service account of client leo-idp-hub-e2e (token carries audience leo-idp-hub, so the
// backend validates it like a browser token). The Cloudflare Access service token headers are sent too (harmless without Access).
import { readFileSync } from 'node:fs';

const BASE = process.env.BASE_URL ?? 'https://camunda-leo-idp-hub.leo6103.com';
const KC = process.env.KEYCLOAK_URL ?? 'https://camunda-auth.leo6103.com/auth/realms/camunda-platform/protocol/openid-connect/token';
const SAMPLES = new URL('../../../processes/invoice-intake/samples/', import.meta.url);
const cf = process.env.CF_ACCESS_CLIENT_ID
  ? { 'CF-Access-Client-Id': process.env.CF_ACCESS_CLIENT_ID, 'CF-Access-Client-Secret': process.env.CF_ACCESS_CLIENT_SECRET } : {};

let passed = 0;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
function check(name, ok, detail = '') {
  if (!ok) { console.error(`  FAIL  ${name} ${detail}`); process.exit(1); }
  passed++;
  console.log(`  ok    ${name}${detail ? '  ' + detail : ''}`);
}

async function token() {
  const r = await fetch(KC, { method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'client_credentials', client_id: 'leo-idp-hub-e2e', client_secret: process.env.LEO_IDP_HUB_E2E_SECRET }) });
  if (!r.ok) throw new Error(`token: ${r.status} ${await r.text()}`);
  return (await r.json()).access_token;
}

let bearer;
async function api(method, path, body, { expect = [200, 201, 204], raw = false } = {}) {
  const headers = { authorization: `Bearer ${bearer}`, ...cf };
  let payload = body;
  if (body && !(body instanceof FormData)) { headers['content-type'] = 'application/json'; payload = JSON.stringify(body); }
  const res = await fetch(BASE + '/api' + path, { method, headers, body: payload });
  const text = await res.text();
  if (!expect.includes(res.status)) throw new Error(`${method} ${path} -> ${res.status}: ${text.slice(0, 300)}`);
  if (raw) return text;
  return text ? JSON.parse(text) : null;
}
function upload(path, file, name = file) {
  const f = new FormData();
  f.append('file', new Blob([readFileSync(new URL(file, SAMPLES))], { type: 'application/pdf' }), name);
  return api('POST', path, f);
}

console.log(`leo-idp-hub e2e against ${BASE}\n`);

console.log('1. security');
const anon = await fetch(BASE + '/api/projects', { headers: cf });
check('API without a token is refused', anon.status === 401, `(${anon.status})`);
const cfg = await (await fetch(BASE + '/api/public/config', { headers: cf })).json();
check('public config tells the SPA which Keycloak client to use', cfg.clientId === 'leo-idp-hub' && cfg.realm === 'camunda-platform');
const bad = await fetch(BASE + '/api/projects', { headers: { ...cf, authorization: 'Bearer not.a.jwt' } });
check('a malformed token is refused', bad.status === 401);
bearer = await token();
const me = await api('GET', '/me');
check('a Keycloak token for audience leo-idp-hub is accepted', !!me.username, `(${me.username})`);

console.log('\n2. design: project, typed fields, documents');
const name = `e2e invoices ${new Date().toISOString().slice(0, 19)}`;
const project = await api('POST', '/projects', { name, description: 'created by e2e.mjs', modelId: 'gpt-4.1', extractorType: 'pdfBox' });
await api('PUT', `/projects/${project.id}/fields`, { fields: [
  { name: 'invoiceNumber', type: 'STRING', prompt: 'The invoice number, labelled Invoice No.', required: true },
  { name: 'totalAmount', type: 'NUMBER', prompt: 'Grand total of the invoice including tax', required: true },
  { name: 'invoiceDate', type: 'DATE', prompt: 'The date the invoice was issued', required: false },
] });
const acme = await upload(`/projects/${project.id}/documents`, 'acme-INV-2026-0412.pdf');
const globex = await upload(`/projects/${project.id}/documents`, 'globex-INV-1001.pdf');
const broken = await upload(`/projects/${project.id}/documents`, 'vandelay-corrupt-scan.pdf');
const note = await upload(`/projects/${project.id}/documents`, 'hooli-delivery-note-DN-552.pdf');
check('4 documents stored', (await api('GET', `/projects/${project.id}/documents`)).length === 4);
const content = await fetch(`${BASE}/api/documents/${acme.id}/content`, { headers: { authorization: `Bearer ${bearer}`, ...cf } });
check('document content round-trips as a PDF', content.headers.get('content-type') === 'application/pdf' && (await content.arrayBuffer()).byteLength === acme.sizeBytes);

console.log('\n3. extract through the cluster (real connector, real OpenAI)');
const r1 = await api('POST', `/projects/${project.id}/documents/${acme.id}/extract`);
check('acme extraction completed', r1.status === 'COMPLETED', r1.error ?? '');
check('invoiceNumber typed as string', r1.normalized.data.invoiceNumber === 'INV-2026-0412', JSON.stringify(r1.normalized.data));
check('totalAmount typed as number 12480', Number(r1.normalized.data.totalAmount) === 12480 && typeof r1.normalized.data.totalAmount === 'number');
check('invoiceDate typed as ISO date', r1.normalized.data.invoiceDate === '2026-11-28', String(r1.normalized.data.invoiceDate));
const dInv = r1.details.invoiceNumber, dTot = r1.details.totalAmount;
check('evidence: the quote and page for the invoice number', /INV-2026-0412/.test(dInv.quote) && dInv.page === 1, JSON.stringify(dInv));
check('the quote was found in the PDF text (not invented)', dInv.grounded === true && dTot.grounded === true);
check('confidence is a real probability per value', dInv.confidence > 0 && dInv.confidence <= 1 && dTot.confidence > 0 && dTot.confidence <= 1,
  `(number ${dInv.confidence}, total ${dTot.confidence})`);
check('tokens and latency recorded, instance link present', r1.totalTokens > 0 && r1.latencyMs > 0 && r1.operateUrl.includes(r1.processInstanceKey),
  `(${r1.totalTokens} tokens, ${r1.latencyMs} ms)`);
const rBroken = await api('POST', `/projects/${project.id}/documents/${broken.id}/extract`);
check('a corrupt PDF is a FAILED run with the connector message, not a 500', rBroken.status === 'FAILED' && /PDF|extract/i.test(rBroken.error), rBroken.error?.slice(0, 80));
const rNote = await api('POST', `/projects/${project.id}/documents/${note.id}/extract`);
check('a delivery note has no invoice: required fields reported missing', rNote.status === 'COMPLETED' && rNote.normalized.missingRequired.includes('totalAmount'),
  JSON.stringify(rNote.normalized?.missingRequired));

// the other OpenAI engine and a smaller model: the model reads the PDF itself, same typed answer
await api('PUT', `/projects/${project.id}`, { name, description: 'created by e2e.mjs', modelId: 'gpt-4.1-mini', extractorType: 'multimodal' });
const rMm = await api('POST', `/projects/${project.id}/documents/${acme.id}/extract`);
check('multimodal engine with gpt-4.1-mini gives the same typed answer', rMm.status === 'COMPLETED' && rMm.modelId === 'gpt-4.1-mini' && rMm.extractorType === 'multimodal'
  && rMm.normalized.data.invoiceNumber === 'INV-2026-0412' && Number(rMm.normalized.data.totalAmount) === 12480, rMm.error ?? JSON.stringify(rMm.normalized?.data));
await api('PUT', `/projects/${project.id}`, { name, description: 'created by e2e.mjs', modelId: 'gpt-4.1', extractorType: 'pdfBox' });

console.log('\n4. test cases and validation');
await api('PUT', `/documents/${acme.id}/test-case`, { invoiceNumber: 'inv-2026-0412', totalAmount: '12,480.00', invoiceDate: '2026-11-28' });
await api('PUT', `/documents/${globex.id}/test-case`, { invoiceNumber: 'INV-1001', totalAmount: 640, invoiceDate: '2026-11-30' });
const v = await api('POST', `/projects/${project.id}/validate`);
check('validation ran both test cases', v.documents === 2 && v.fieldsChecked === 6, `(${v.fieldsPassed}/${v.fieldsChecked} fields)`);
check('all 6 fields match (case/format-insensitive)', v.fieldsPassed === 6, JSON.stringify(v.cases.flatMap((c) => c.checks.filter((x) => !x.passed))));
const saved = await api('GET', `/projects/${project.id}/validation`);
check('the validation result is stored (a reload keeps it)', saved.validation?.fieldsPassed === v.fieldsPassed && saved.validation.documents === 2);
const runs = await api('GET', `/projects/${project.id}/runs`);
check('every extraction is in the run history', runs.length >= 5 && runs.some((r) => r.status === 'FAILED'), `(${runs.length} runs)`);

console.log('\n5. publish and use');
const v1 = await api('POST', `/projects/${project.id}/versions`, { accuracy: v.accuracy });
check('version 1 published', v1.version === 1 && v1.accuracy === 1);
const tpl = JSON.parse(await api('GET', `/versions/${v1.id}/template`, undefined, { raw: true }));
const prop = (n) => tpl.properties.find((p) => p.binding?.name === n || p.binding?.key === n || p.binding?.property === n);
check('template targets our connector leo:idp-extract:1 with the shared OpenAI secrets',
  prop('type').value === 'leo:idp-extract:1' && prop('headers').value === '{{secrets.IDP_OPENAI_COMPATIBLE_HEADERS}}' && prop('endpoint').value === '{{secrets.IDP_OPENAI_COMPATIBLE_ENDPOINT}}');
check('template carries the three typed fields', JSON.parse(prop('fields').value.slice(1)).map((f) => f.type).join() === 'STRING,NUMBER,DATE');

// editing the project afterwards must not change what version 1 deploys
await api('PUT', `/projects/${project.id}/fields`, { fields: [{ name: 'onlyOne', type: 'STRING', prompt: 'changed', required: true }] });
const processId = `leo-e2e-${Date.now()}`;
const proc = await api('POST', `/versions/${v1.id}/processes`, { processId, processName: 'e2e intake', layout: 'REVIEW' });
check('process generated from v1 and deployed', proc.processDefinitionKey && proc.processVersion >= 1, `(${processId} key ${proc.processDefinitionKey})`);
const bpmn = await api('GET', `/processes/${proc.id}/bpmn`, undefined, { raw: true });
check('process has the template applied, with the published fields (not the later edit)',
  bpmn.includes(`zeebe:modelerTemplate="${tpl.id}"`) && bpmn.includes('totalAmount') && !bpmn.includes('onlyOne'));

async function runProcess2(p, file) {
  const f = new FormData();
  f.append('file', new Blob([readFileSync(new URL(file, SAMPLES))], { type: 'application/pdf' }), file);
  const started = await api('POST', `/processes/${p.id}/instances`, f);
  for (let i = 0; i < 40; i++) {
    await sleep(3000);
    const inst = await api('GET', `/instances/${started.processInstanceKey}`);
    const path = inst.elements.map((e) => e.name);
    if (inst.state === 'COMPLETED' || path.includes('Review extraction') || inst.incidents.length) return { ...inst, path };
  }
  throw new Error('strict instance did not settle');
}

async function runProcess(file, label) {
  const f = new FormData();
  f.append('file', new Blob([readFileSync(new URL(file, SAMPLES))], { type: 'application/pdf' }), file);
  const started = await api('POST', `/processes/${proc.id}/instances`, f);
  for (let i = 0; i < 40; i++) {
    await sleep(3000);
    const inst = await api('GET', `/instances/${started.processInstanceKey}`);
    const path = inst.elements.map((e) => e.name);
    if (inst.state === 'COMPLETED' || path.includes('Review extraction') || inst.incidents.length) return { ...inst, path, key: started.processInstanceKey };
  }
  throw new Error(`${label}: instance ${started.processInstanceKey} did not settle`);
}
const good = await runProcess('globex-INV-1001.pdf', 'globex');
check('a clean invoice goes straight through to "Data extracted"', good.state === 'COMPLETED' && good.path.includes('Data extracted'), good.path.join(' > '));
check('the process variables hold the typed data and the evidence', good.variables.extractionDetails?.invoiceNumber?.grounded === true && good.variables.extractionDetails.invoiceNumber.page === 1);
check('the process variables hold the typed data', good.variables.extractedData?.invoiceNumber === 'INV-1001' && Number(good.variables.extractedData?.totalAmount) === 640,
  JSON.stringify(good.variables.extractedData));
const review = await runProcess('hooli-delivery-note-DN-552.pdf', 'delivery note');
check('a document with missing fields waits in "Review extraction"', review.state === 'ACTIVE' && review.path.includes('Review extraction'), review.path.join(' > '));
check('the missing required fields are in the variables', review.variables.extractionMissingFields?.includes('invoiceNumber'), JSON.stringify(review.variables.extractionMissingFields));
const failed = await runProcess('vandelay-corrupt-scan.pdf', 'corrupt');
check('a broken PDF takes the error path to review, with the reason', failed.path.includes('Review extraction') && /PDF/.test(String(failed.variables.extractionError)), String(failed.variables.extractionError).slice(0, 70));

// instances started through the hub join the review queue; reviewing one finishes its user task
const queue = await api('GET', `/projects/${project.id}/review`);
const queued = queue.find((r) => r.processInstanceKey === review.key);
check('the delivery note instance is in the hub review queue', queued?.kind === 'PROCESS' && queued.normalized.needsReview === true
  && queued.normalized.validation.invoiceNumber.status !== 'OK', queued ? queued.normalized.validation.invoiceNumber.status : 'not queued');
check('the clean invoice instance is not queued', !queue.some((r) => r.processInstanceKey === good.key));
await api('POST', `/runs/${queued.id}/review`, { values: { invoiceNumber: 'DN-552', totalAmount: '0' }, saveAsTestCase: false });
let finished;
for (let i = 0; i < 15; i++) {
  await sleep(2000);
  finished = await api('GET', `/instances/${review.key}`);
  if (finished.state === 'COMPLETED') break;
}
check('reviewing in the hub completed the "Review extraction" user task', finished.state === 'COMPLETED' && finished.path?.includes?.('Reviewed') !== false, finished.state);
check('and it left the queue', !(await api('GET', `/projects/${project.id}/review`)).some((r) => r.id === queued.id));

// the review rule on the real engine: strict threshold 1.0 => every value that is not at probability 1.0 goes to a person
await api('PUT', `/projects/${project.id}/fields`, { fields: [
  { name: 'invoiceNumber', type: 'STRING', prompt: 'The invoice number, labelled Invoice No.', required: true },
  { name: 'totalAmount', type: 'NUMBER', prompt: 'Grand total of the invoice including tax', required: true }] });
await api('PUT', `/projects/${project.id}`, { name, description: 'created by e2e.mjs', modelId: 'gpt-4.1', extractorType: 'pdfBox', confidenceThreshold: 1.0 });
const v2 = await api('POST', `/projects/${project.id}/versions`, {});
const tpl2 = JSON.parse(await api('GET', `/versions/${v2.id}/template`, undefined, { raw: true }));
check('version 2 carries the strict threshold in the template', tpl2.properties.find((p) => p.binding?.key === 'leoConfidenceThreshold').value === '1.0'
  && tpl2.properties.find((p) => p.binding?.key === 'resultExpression').value.includes('d.confidence < 1.0'));
const proc2 = await api('POST', `/versions/${v2.id}/processes`, { processId: processId + '-strict', processName: 'e2e strict', layout: 'REVIEW' });
const strict = await runProcess2(proc2, 'acme-INV-2026-0412.pdf');
const details = strict.variables.extractionDetails;
const expectLow = Object.entries(details).filter(([n, d]) => strict.variables.extractedData[n] != null && ((d.confidence != null && d.confidence < 1.0) || d.grounded === false)).map(([n]) => n).sort();
const gotLow = [...(strict.variables.extractionLowConfidenceFields ?? [])].sort();
check('FEEL on the cluster flags exactly the values the rule says', JSON.stringify(gotLow) === JSON.stringify(expectLow), `flagged ${JSON.stringify(gotLow)}`);
check('the instance goes to review iff something is flagged', expectLow.length ? strict.path.includes('Review extraction') : strict.state === 'COMPLETED', strict.path.join(' > '));

console.log('\n5b. the templates arrived in Camunda Hub by themselves (no download/upload/publish)');
const HUB = process.env.HUB_URL ?? 'https://camunda-hub.leo6103.com';
const kcToken = process.env.HUB_SYNC_CLIENT_SECRET && await fetch(KC, { method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded', ...cf },
  body: new URLSearchParams({ grant_type: 'client_credentials', client_id: 'leo-idp-hub-sync', client_secret: process.env.HUB_SYNC_CLIENT_SECRET }) }).then((r) => r.json());
const hubStatus = await api('GET', '/hub');
check('hub sync is configured and Hub answers', hubStatus.enabled && !hubStatus.error, hubStatus.error ?? `-> project "${hubStatus.project}"`);
check('both versions got a Hub version key on publish', !!v1.hubVersionKey && !!v2.hubVersionKey && v1.hubVersionKey !== v2.hubVersionKey);
if (!kcToken) console.log('  skip  direct Hub checks (set HUB_SYNC_CLIENT_SECRET to read Hub back)');
else {
  const hub = async (path, init = {}) => {
    const r = await fetch(`${HUB}/api/v2${path}`, { ...init, headers: { authorization: `Bearer ${kcToken.access_token}`, 'content-type': 'application/json', ...cf } });
    return { status: r.status, body: r.status === 204 ? null : await r.json().catch(() => null) };
  };
  const hv1 = (await hub(`/versions/${v1.hubVersionKey}`)).body, hv2 = (await hub(`/versions/${v2.hubVersionKey}`)).body;
  check('Hub versions are shared organization-wide (that is what lists them in "Choose element template")', hv1?.organizationPublic === true && hv2?.organizationPublic === true);
  check('one Hub file per project: v1 and v2 are versions of the same file', hv1.fileKey === hv2.fileKey);
  const file = (await hub(`/files/${hv2.fileKey}`)).body;
  const inHub = JSON.parse(file.content);
  check('the Hub file is an element template with our id and the newest version', file.type === 'element-template' && inHub.id === tpl2.id && inHub.version === tpl2.version, `(${file.name}, template v${inHub.version})`);
  const del = await hub(`/files/${hv2.fileKey}`, { method: 'DELETE' });
  check('cleanup: test template removed from Hub', [200, 204].includes(del.status), `(HTTP ${del.status})`);
}

console.log('\n6. cleanup');
await api('DELETE', `/projects/${project.id}`);
await api('GET', `/projects/${project.id}`, undefined, { expect: [404] });
check('project deleted with its documents, runs, versions', true);
console.log(`\n${passed} checks passed. Deployed process ${processId} and instances ${good.key}, ${review.key}, ${failed.key} are left in the cluster (see Operate).`);
