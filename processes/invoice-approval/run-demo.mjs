// Deploys the invoice approval process and drives a batch of invoices through it end to end:
// upload each sample PDF to the Camunda document store, start an instance, play the approvers
// (complete the user tasks the way each scenario says), wait for every instance to finish and
// write RESULTS.md. Zero dependencies, Node 22.
//
//   CAMUNDA_CLIENT_SECRET=... node run-demo.mjs            # deploy + run all scenarios
//   CAMUNDA_CLIENT_SECRET=... node run-demo.mjs deploy     # deploy only
//   CAMUNDA_CLIENT_SECRET=... node run-demo.mjs start soylent-INV-88.pdf   # one instance, approve it in Tasklist
//
// Needs a client allowed to deploy, start instances and complete user tasks (the platform's
// `orchestration` client has the admin role).
import { readFileSync, writeFileSync } from 'node:fs';

const REST = (process.env.CAMUNDA_REST_URL ?? 'https://camunda.leo6103.com/v2').replace(/\/+$/, '');
const TOKEN_URL = process.env.CAMUNDA_OAUTH_URL ?? 'https://camunda-auth.leo6103.com/auth/realms/camunda-platform/protocol/openid-connect/token';
const CLIENT_ID = process.env.CAMUNDA_CLIENT_ID ?? 'orchestration';
const CLIENT_SECRET = process.env.CAMUNDA_CLIENT_SECRET;
const OPERATE = process.env.OPERATE_URL ?? 'https://camunda.leo6103.com/operate';
const here = (f) => new URL(f, import.meta.url);
// Overrides used by docs/issues/repro to deploy a deliberately broken variant next to the real one.
const PROCESS_ID = process.env.PROCESS_ID ?? 'invoice-approval';
const BPMN_FILE = process.env.BPMN_FILE ? new URL(process.env.BPMN_FILE, `file://${process.cwd()}/`) : here('invoice-approval.bpmn');
const RPA_ID = process.env.RPA_ID ?? 'post-invoice-legacy-erp';
const RPA_SCRIPT = process.env.RPA_SCRIPT ? new URL(process.env.RPA_SCRIPT, `file://${process.cwd()}/`) : here('post-invoice-legacy-erp.robot');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// What each invoice is for, and how the "people" in the process answer.
const SCENARIOS = [
  { file: 'globex-INV-1001.pdf', supplier: 'Globex Office Supplies', purchaseOrder: 'PO-55201', poAmount: 640, expect: 'auto-approved, posted' },
  { file: 'acme-INV-2026-0412.pdf', supplier: 'ACME Components Ltd.', purchaseOrder: 'PO-55120', poAmount: 12480, expect: 'finance approves, posted',
    approve: { approved: true, approvalComment: 'Matches PO-55120 and the goods receipt.' } },
  { file: 'soylent-INV-88.pdf', supplier: 'Soylent Packaging JSC', purchaseOrder: 'PO-55233', poAmount: 2101, expect: 'manager approves, posted',
    approve: { approved: true, approvalComment: 'OK, packaging for the December run.' } },
  { file: 'initech-HD-0099.pdf', supplier: 'Initech Software Services', purchaseOrder: 'PO-55190', poAmount: 4250, expect: 'manager rejects, supplier notified',
    approve: { approved: false, approvalComment: 'Duplicate: November was already billed on HD-0098.' } },
  { file: 'umbrella-UMB-3307.pdf', supplier: 'Umbrella Logistics Co.', purchaseOrder: 'PO-55170', poAmount: 2900, expect: 'PO mismatch, auto-rejected' },
  { file: 'hooli-delivery-note-DN-552.pdf', supplier: 'Hooli Hardware Trading', purchaseOrder: 'PO-55250', expect: 'not an invoice: clerk completes data, then auto-approved',
    completeData: { invoiceNumber: 'HL-INV-552', totalAmount: 870 } },
  { file: 'vandelay-corrupt-scan.pdf', supplier: 'Vandelay Industries', purchaseOrder: 'PO-55260', poAmount: 5400, expect: 'unreadable file: extraction fails, clerk types the data, manager approves',
    completeData: { invoiceNumber: 'VI-2026-17', totalAmount: 5400 },
    approve: { approved: true, approvalComment: 'Checked against the paper copy.' } },
  { file: 'stark-INV-9001.pdf', supplier: 'Stark Industrial Supply', purchaseOrder: 'PO-55300', poAmount: 64800, expect: 'finance approves, the legacy ERP refuses (over its signing limit), clerk parks it',
    approve: { approved: true, approvalComment: 'Approved, capex budget CX-12.' },
    erpRefusal: { erpResolution: 'Second signature requested on screen AP-115.' } },
  { file: 'acme-INV-2026-0412.pdf', supplier: 'ACME Components Ltd.', purchaseOrder: 'PO-55120', poAmount: 12480, expect: 'same invoice sent twice: the legacy ERP refuses the duplicate',
    approve: { approved: true, approvalComment: 'Looks like the same one, let the ERP decide.' },
    erpRefusal: { erpResolution: 'Duplicate, nothing to do.' } },
];

// ---- REST client --------------------------------------------------------------------------------
let token = null;
let tokenExp = 0;
async function auth() {
  if (token && Date.now() < tokenExp - 30_000) return token;
  if (!CLIENT_SECRET) throw new Error('set CAMUNDA_CLIENT_SECRET');
  const res = await fetch(TOKEN_URL, {
    method: 'POST',
    headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'client_credentials', client_id: CLIENT_ID, client_secret: CLIENT_SECRET, audience: 'orchestration-api' }),
  });
  if (!res.ok) throw new Error(`token: ${res.status} ${await res.text()}`);
  const d = await res.json();
  token = d.access_token;
  tokenExp = Date.now() + d.expires_in * 1000;
  return token;
}

// Retries 502/503/504 and network errors: the Cloudflare tunnel occasionally re-registers its
// connections and answers 502 for a second or two.
async function api(method, path, body, attempt = 0) {
  const isForm = body instanceof FormData;
  let res;
  try {
    res = await fetch(REST + path, {
      method,
      headers: { authorization: `Bearer ${await auth()}`, ...(body && !isForm ? { 'content-type': 'application/json' } : {}) },
      body: isForm ? body : body ? JSON.stringify(body) : undefined,
    });
  } catch (err) {
    if (attempt < 4) { await sleep(1000 * 2 ** attempt); return api(method, path, body, attempt + 1); }
    throw err;
  }
  const text = await res.text();
  if ([502, 503, 504].includes(res.status) && attempt < 4) { await sleep(1000 * 2 ** attempt); return api(method, path, body, attempt + 1); }
  if (!res.ok) throw new Error(`${method} ${path} -> ${res.status}: ${text.slice(0, 400).replace(/\s+/g, ' ')}`);
  return text ? JSON.parse(text) : null;
}

// ---- steps ----------------------------------------------------------------------------------------
async function deploy() {
  const form = new FormData();
  if (RPA_ID === 'post-invoice-legacy-erp') writeFileSync(here('post-invoice-legacy-erp.rpa'), rpaResource());
  form.append('resources', new Blob([readFileSync(BPMN_FILE)], { type: 'text/xml' }), `${PROCESS_ID}.bpmn`);
  form.append('resources', new Blob([rpaResource()], { type: 'application/json' }), `${RPA_ID}.rpa`);
  for (const [file, type] of [
    ['invoice-approval-route.dmn', 'text/xml'],
    ['invoice-approval.form', 'application/json'], ['invoice-data.form', 'application/json'],
    ['invoice-erp-refusal.form', 'application/json'],
  ]) form.append('resources', new Blob([readFileSync(here(file))], { type }), file);
  const res = await api('POST', '/deployments', form);
  for (const d of res.deployments) {
    for (const [kind, v] of Object.entries(d).filter(([, x]) => x)) {
      console.log(`deployed ${kind} ${v.processDefinitionId ?? v.decisionDefinitionId ?? v.decisionRequirementsId ?? v.formId ?? v.resourceId} v${v.version ?? v.processDefinitionVersion ?? v.decisionDefinitionVersion ?? ''}`);
    }
  }
}

// An RPA resource is JSON with the Robot Framework script inside (the format Hub writes). The script
// lives as a plain .robot file for review; the .rpa is regenerated on every deploy.
function rpaResource() {
  return JSON.stringify({
    id: RPA_ID,
    name: RPA_ID === 'post-invoice-legacy-erp' ? 'Post invoice in legacy ERP' : `Post invoice in legacy ERP (${RPA_ID})`,
    executionPlatform: 'Camunda Cloud',
    executionPlatformVersion: '8.10.0',
    script: readFileSync(RPA_SCRIPT, 'utf8'),
  }, null, 2) + '\n';
}

async function uploadDocument(file) {
  const form = new FormData();
  form.append('file', new Blob([readFileSync(here(`samples/${file}`))], { type: 'application/pdf' }), file);
  form.append('metadata', new Blob([JSON.stringify({ contentType: 'application/pdf', fileName: file })], { type: 'application/json' }));
  return api('POST', '/documents', form);
}

async function start(s) {
  const document = await uploadDocument(s.file);
  const variables = { document, supplier: s.supplier, currency: 'USD', purchaseOrder: s.purchaseOrder, poAmount: s.poAmount ?? null, sourceFile: s.file };
  const pi = await api('POST', '/process-instances', { processDefinitionId: PROCESS_ID, variables });
  console.log(`started ${pi.processInstanceKey}  ${s.file}  (${s.expect})`);
  return { ...s, key: pi.processInstanceKey, startedAt: Date.now() };
}

const search = async (path, filter) => (await api('POST', path, { filter, page: { limit: 100 } })).items ?? [];

async function variables(key) {
  const items = await search('/variables/search', { processInstanceKey: key });
  const out = {};
  for (const v of items) {
    let value = v.value;
    if (v.isTruncated) value = (await api('GET', `/variables/${v.variableKey}`)).value;
    try { out[v.name] = JSON.parse(value); } catch { out[v.name] = value; }
  }
  return out;
}

// Plays the people in the process: whoever owns an open user task answers as the scenario says.
async function actOnUserTasks(runs) {
  for (const r of runs) {
    if (r.done) continue;
    const tasks = await search('/user-tasks/search', { processInstanceKey: r.key, state: 'CREATED' });
    for (const t of tasks) {
      const answer = { Task_CompleteData: r.completeData, Task_Approve: r.approve, Task_HandleErpRejection: r.erpRefusal }[t.elementId];
      if (!answer) { console.log(`  ${r.key}: no answer scripted for ${t.elementId}, leaving it open`); continue; }
      await api('POST', `/user-tasks/${t.userTaskKey}/completion`, { variables: answer });
      (r.tasks ??= []).push({ task: t.name ?? t.elementId, group: (t.candidateGroups ?? []).join(','), answer });
      console.log(`  ${r.key}: completed "${t.name ?? t.elementId}" (${(t.candidateGroups ?? []).join(',') || 'no group'}) with ${JSON.stringify(answer)}`);
    }
  }
}

async function waitAll(runs, timeoutMs = 300_000) {
  const until = Date.now() + timeoutMs;
  while (Date.now() < until) {
    await actOnUserTasks(runs);
    for (const r of runs.filter((x) => !x.done)) {
      const [pi] = await search('/process-instances/search', { processInstanceKey: r.key });
      const incidents = await search('/incidents/search', { processInstanceKey: r.key, state: 'ACTIVE' });
      if (incidents.length) { r.done = true; r.state = 'INCIDENT'; r.incident = incidents[0].errorMessage; }
      else if (pi && pi.state !== 'ACTIVE') { r.done = true; r.state = pi.state; r.endDate = pi.endDate; }
    }
    const open = runs.filter((r) => !r.done).length;
    if (!open) return;
    process.stdout.write(`  waiting for ${open} instance(s)...\n`);
    await sleep(4000);
  }
  for (const r of runs.filter((x) => !x.done)) r.state = 'TIMED OUT (still active)';
}

async function collect(r) {
  const v = await variables(r.key);
  const ends = await search('/element-instances/search', { processInstanceKey: r.key, type: 'END_EVENT' });
  const path = (await search('/element-instances/search', { processInstanceKey: r.key }))
    .sort((a, b) => String(a.startDate).localeCompare(String(b.startDate)))
    .filter((e) => /TASK|END_EVENT|BOUNDARY/.test(e.type))
    .map((e) => e.elementName ?? e.elementId);
  return {
    ...r, vars: v, end: ends[0]?.elementName ?? ends[0]?.elementId ?? '-', path,
    seconds: r.endDate ? Math.round((Date.parse(r.endDate) - r.startedAt) / 1000) : null,
  };
}

function report(results) {
  const money = (n) => (typeof n === 'number' ? n.toLocaleString('en-US', { minimumFractionDigits: 2 }) : '-');
  const rows = results.map((r) => {
    const v = r.vars;
    const people = (r.tasks ?? []).map((t) => `${t.task} [${t.group || '-'}]: ${t.answer.approved === undefined ? JSON.stringify(t.answer) : t.answer.approved ? 'approved' : 'rejected'}`).join('; ') || '-';
    const outcome = v.outcome === 'POSTED' ? `**Posted** in legacy ERP as ${v.erpDocumentId} (by RPA)`
      : v.outcome === 'REJECTED' ? `**Rejected**: ${v.rejectionReason}`
      : v.erpError ? `**Parked**: ERP said "${v.erpError}"`
      : r.incident ? `Incident: ${r.incident}` : r.state;
    return `| ${r.file} | \`${v.extraction?.invoiceNumber ?? 'null'}\` / ${money(typeof v.extraction?.totalAmount === 'number' ? v.extraction.totalAmount : Number(v.extraction?.totalAmount) || null)} | ${v.invoiceNumber ?? '-'} / ${money(v.totalAmount)} | ${money(v.poAmount)} | ${v.decision?.route ?? '-'}${v.decision?.approverGroup ? ` (${v.decision.approverGroup})` : ''} | ${people} | ${outcome} | ${r.seconds ?? '-'} s | [${r.key}](${OPERATE}/processes/${r.key}) |`;
  });
  const md = [
    '# Invoice approval: latest demo run',
    '',
    `Run at ${new Date().toISOString()} against \`${REST}\`, generated by \`run-demo.mjs\`. Extraction: Hub IDP template "Invoice header fields" v1 (PDFBox + OpenAI gpt-4.1). ERP posting: Camunda RPA worker driving the legacy web ERP.`,
    '',
    '| Document | IDP extracted (number / total) | Used (number / total) | PO amount | Route | People | Outcome | Duration | Instance |',
    '|---|---|---|---|---|---|---|---|---|',
    ...rows,
    '',
    '## Path through the process',
    '',
    ...results.map((r) => `- **${r.file}**: ${r.path.join(' → ')}`),
    '',
  ].join('\n');
  writeFileSync(process.env.RESULTS_FILE ? new URL(process.env.RESULTS_FILE, `file://${process.cwd()}/`) : here('RESULTS.md'), md);
  console.log('\n' + md);
}

// ---- main ---------------------------------------------------------------------------------------
const cmd = process.argv[2] ?? 'all';
// `start <file>`: start one scenario and leave its user tasks open, to handle them in Tasklist.
if (cmd === 'start') {
  const s = SCENARIOS.find((x) => x.file === process.argv[3]);
  if (!s) throw new Error(`unknown sample, pick one of: ${SCENARIOS.map((x) => x.file).join(', ')}`);
  await start(s);
}
if (cmd === 'deploy' || cmd === 'all') await deploy();
if (cmd === 'run' || cmd === 'all') {
  if (cmd === 'all') await sleep(2000);
  const runs = [];
  const only = cmd === 'run' ? process.argv[3] : undefined; // `run <file>`: just that sample, fully driven
  for (const s of SCENARIOS.filter((x) => !only || x.file === only)) runs.push(await start(s));
  await waitAll(runs);
  await sleep(3000); // let the secondary storage catch up with the last variables
  report(await Promise.all(runs.map(collect)));
}
