// Verifies the runtime IDP metrics end to end: a known set of documents goes through a process generated from a new
// template, then every metric is compared, layer by layer, with what the engine itself recorded for those instances.
//
//   ground truth  : the instances in Camunda (path taken, extractionError, extractionMetadata tokens and cost)
//   layer 1       : the /actuator/prometheus endpoints of leo-idp-connector and leo-idp-hub (what is emitted)
//   layer 2       : Prometheus (what was scraped and stored)
//   layer 3       : Grafana, with the expressions of the provisioned dashboard (what a person sees)
//
//   set -a; . .creds/.env.platform; . .creds/.env.cf-access.camunda-agent; set +a
//   node services/leo-idp-hub/e2e/metrics-e2e.mjs
//
// Needs ssh access to the VPS (Prometheus and the metrics ports have no public route). Real OpenAI calls: 5 documents (~$0.007), plus one refused for an unknown model.
// The template's failure alert is left firing for ~15 minutes afterwards (it is a test template; it resolves by itself).
import { readFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';

const BASE = process.env.BASE_URL ?? 'https://camunda-leo-idp-hub.leo6103.com';
const GRAFANA = process.env.GRAFANA_URL ?? 'https://camunda-grafana.leo6103.com';
const KC = process.env.KEYCLOAK_URL ?? 'https://camunda-auth.leo6103.com/auth/realms/camunda-platform/protocol/openid-connect/token';
const VPS = process.env.VPS_HOST ?? 'leo-hetzner-vps-01';
const DEMO = new URL('../../../processes/invoice-intake/', import.meta.url); // template.json, corpus.json, samples/
const PRICE = { input: 2.0, output: 8.0 }; // gpt-4.1 per 1M tokens, the connector's default list price
const cf = { 'CF-Access-Client-Id': process.env.CF_ACCESS_CLIENT_ID, 'CF-Access-Client-Secret': process.env.CF_ACCESS_CLIENT_SECRET };

let passed = 0;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
function check(name, ok, detail = '') {
  if (!ok) { console.error(`  FAIL  ${name} ${detail}`); process.exitCode = 1; return false; }
  passed++;
  console.log(`  ok    ${name}${detail ? '  ' + detail : ''}`);
  return true;
}
const near = (a, b, eps = 1e-6) => Math.abs(a - b) <= eps;
const label = (i) => i.name;

const bearer = (await (await fetch(KC, { method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' },
  body: new URLSearchParams({ grant_type: 'client_credentials', client_id: 'leo-idp-hub-e2e', client_secret: process.env.LEO_IDP_HUB_E2E_SECRET }) })).json()).access_token;
async function api(method, path, body, { raw = false } = {}) {
  const headers = { authorization: `Bearer ${bearer}`, ...cf };
  let payload = body;
  if (body && !(body instanceof FormData)) { headers['content-type'] = 'application/json'; payload = JSON.stringify(body); }
  const res = await fetch(BASE + '/api' + path, { method, headers, body: payload });
  const text = await res.text();
  if (!res.ok) throw new Error(`${method} ${path} -> ${res.status}: ${text.slice(0, 300)}`);
  return raw ? text : text ? JSON.parse(text) : null;
}
const vps = (cmd) => execFileSync('ssh', [VPS, cmd], { encoding: 'utf8', maxBuffer: 32 << 20 });

/** Prometheus text format -> [{name, labels, value}] for our metrics only (curl from the hub's container: busybox wget in the Prometheus image does not resolve container names). */
function scrape(target) {
  const out = [];
  for (const line of vps(`docker exec leo-idp-hub curl -fsS http://${target}/actuator/prometheus`).split('\n')) {
    const m = line.match(/^(leo_idp_[a-z_]+)\{(.*)\} (\S+)/);
    if (!m) continue;
    const labels = Object.fromEntries([...m[2].matchAll(/(\w+)="((?:[^"\\]|\\.)*)"/g)].map((x) => [x[1], x[2]]));
    out.push({ name: m[1], labels, value: Number(m[3]) });
  }
  return out;
}
const sumOf = (rows, name, where = {}) => rows.filter((r) => r.name === name && Object.entries(where).every(([k, v]) => r.labels[k] === v))
  .reduce((a, r) => a + r.value, 0);
async function prom(q) {
  const r = JSON.parse(vps(`docker exec prometheus wget -qO- 'http://localhost:9090/api/v1/query?query=${encodeURIComponent(q)}'`));
  if (r.status !== 'success') throw new Error(`prometheus: ${JSON.stringify(r).slice(0, 300)}`);
  return r.data.result.length ? Number(r.data.result[0].value[1]) : 0;
}
async function grafana(expr) {
  const res = await fetch(`${GRAFANA}/api/ds/query`, { method: 'POST', headers: { 'content-type': 'application/json', ...cf },
    body: JSON.stringify({ from: 'now-1h', to: 'now', queries: [{ refId: 'A', datasource: { uid: 'prometheus' }, expr, instant: true, range: false }] }) });
  if (!res.ok) throw new Error(`grafana ${res.status}: ${(await res.text()).slice(0, 300)}`);
  const frame = (await res.json()).results.A.frames?.[0];
  return frame?.data?.values?.[1]?.[0] ?? 0;
}

console.log(`leo-idp metrics e2e: ${BASE}, ${GRAFANA}, Prometheus on ${VPS}\n`);

console.log('1. a new template, published, and a process built from it');
const name = `e2e metrics ${new Date().toISOString().slice(0, 19)}`;
const tpl = JSON.parse(readFileSync(new URL('template.json', DEMO))); // the demo's own template, under another name
const project = await api('POST', '/projects', { name, description: 'created by metrics-e2e.mjs', modelId: tpl.modelId, extractorType: tpl.extractorType, confidenceThreshold: tpl.confidenceThreshold });
await api('PUT', `/projects/${project.id}/fields`, { fields: tpl.fields });
const version = await api('POST', `/projects/${project.id}/versions`, { scope: 'WORKSPACE' });
const T = version.templateId;
const processId = `leo-metrics-${Date.now()}`;
const proc = await api('POST', `/versions/${version.id}/processes`, { processId, processName: 'metrics e2e', layout: 'MINIMAL' });
const bpmn = await api('GET', `/processes/${proc.id}/bpmn`, undefined, { raw: true });
check('the generated process names its template to the connector', bpmn.includes(`key="leoTemplateId" value="${T}"`) && bpmn.includes('key="leoTemplateVersion" value="1"'), T);
check('nothing is counted for the template yet', sumOf(scrape('leo-idp-connector:8080'), 'leo_idp_extractions_total', { template_id: T }) === 0);

console.log('\n2. the corpus (processes/invoice-intake/corpus.json) + one run with a model that does not exist');
const ROOT = new URL('samples/', DEMO);
const corpus = [
  ...JSON.parse(readFileSync(new URL('corpus.json', DEMO))).documents.map((d) => ({ ...d, via: 'hub' })),
  { file: 'acme-INV-2026-0412.pdf', contentType: 'application/pdf', via: 'bad-model', route: 'failed', error: 'OPENAI_ERROR', reasons: {},
    tests: 'a good invoice through a copy of the process that asks for model gpt-4.1-does-not-exist (no tokens billed)' },
];

/** Runs a shell snippet in the hub's container with $T = a cluster token of the hub's own client (its env has the secret). */
function cluster(snippet) {
  const token = 'T=$(curl -fsS -d grant_type=client_credentials -d client_id=${CAMUNDA_CLIENT_ID:-leo-idp-hub-backend} '
    + '-d "client_secret=$CAMUNDA_CLIENT_SECRET" -d audience=orchestration-api "$CAMUNDA_TOKEN_URL" '
    + "| sed 's/.*\"access_token\":\"\\([^\"]*\\)\".*/\\1/'); ";
  return execFileSync('ssh', [VPS, 'docker exec -i leo-idp-hub sh -s'], { input: token + snippet, encoding: 'utf8' }).trim();
}
const toContainer = (path, bytes) => execFileSync('ssh', [VPS, `docker exec -i leo-idp-hub sh -c "cat > ${path}"`], { input: bytes });

/** The generated process again, with a model that does not exist, deployed straight to the cluster (same template headers). */
function deployBadModel() {
  const bad = bpmn.replace(/source="gpt-4\.1" target="model"/, 'source="gpt-4.1-does-not-exist" target="model"')
    .replaceAll(`id="${processId}"`, `id="${processId}-bad-model"`);
  if (!bad.includes('gpt-4.1-does-not-exist')) throw new Error('model input not found in the generated BPMN');
  toContainer('/tmp/bad-model.bpmn', bad);
  return cluster('curl -fsS -H "Authorization: Bearer $T" -F resources=@/tmp/bad-model.bpmn "$CAMUNDA_REST_URL/deployments" > /dev/null && echo deployed');
}
function startBadModel(doc, name) {
  toContainer('/tmp/bad-model-doc', readFileSync(new URL(doc.file, ROOT)));
  const meta = JSON.stringify({ contentType: doc.contentType, fileName: name });
  const ref = cluster(`curl -fsS -H "Authorization: Bearer $T" -F "file=@/tmp/bad-model-doc;type=${doc.contentType};filename=${name}" `
    + `-F 'metadata=${meta};type=application/json' "$CAMUNDA_REST_URL/documents"`);
  toContainer('/tmp/bad-model-start.json', JSON.stringify({ processDefinitionId: `${processId}-bad-model`, variables: { document: JSON.parse(ref) } }));
  const started = cluster('curl -fsS -H "Authorization: Bearer $T" -H "content-type: application/json" -d @/tmp/bad-model-start.json "$CAMUNDA_REST_URL/process-instances"');
  return String(JSON.parse(started).processInstanceKey);
}

if (corpus.some((d) => d.via === 'bad-model')) console.log(`        ${deployBadModel()}: ${processId}-bad-model (same template headers, model gpt-4.1-does-not-exist)`);
const instances = [];
for (const doc of corpus) {
  const name = doc.file.split('/').pop();
  let processInstanceKey;
  if (doc.via === 'bad-model') processInstanceKey = startBadModel(doc, name);
  else {
    const f = new FormData();
    f.append('file', new Blob([readFileSync(new URL(doc.file, ROOT))], { type: doc.contentType }), name);
    ({ processInstanceKey } = await api('POST', `/processes/${proc.id}/instances`, f));
  }
  let inst;
  for (let i = 0; i < 40; i++) {
    await sleep(3000);
    inst = await api('GET', `/instances/${processInstanceKey}`);
    const path = inst.elements.map((e) => e.name);
    if (inst.state === 'COMPLETED' || inst.incidents.length) break; // MINIMAL: every route ends the instance
  }
  // the variables are exported a little after the element: wait for the extraction result to be readable
  for (let i = 0; i < 10 && !inst.variables.extractionMetadata && !inst.variables.extractionErrorCode; i++) {
    await sleep(2000);
    inst = await api('GET', `/instances/${processInstanceKey}`);
  }
  const path = inst.elements.map((e) => e.name);
  const got = { ...doc, name, key: processInstanceKey, path, vars: inst.variables, straight: path.includes('Data ready'),
    review: path.includes('Needs a check') || path.includes('Extraction failed'), code: inst.variables.extractionErrorCode ?? null };
  instances.push(got);
  console.log(`        ${name.padEnd(34)} ${String(path.slice(-1)[0] ?? '?').padEnd(18)} ${got.code ?? ''}${doc.via === 'bad-model' ? '  (bad-model process)' : ''}`);
}

console.log('\n3. ground truth, from the instances in Camunda');
const viaHub = instances.filter((i) => i.via === 'hub');
const byCode = {};
for (const i of instances) if (i.code) byCode[i.code] = (byCode[i.code] ?? 0) + 1;
const truth = {
  runs: instances.length,
  failed: instances.filter((i) => i.code).length,
  byCode,
  straight: viaHub.filter((i) => i.straight).length, // STP counts only the processes the hub built
  review: viaHub.filter((i) => i.review).length,
  hubFailed: viaHub.filter((i) => i.code).length,
  input: instances.reduce((a, i) => a + (i.vars.extractionMetadata?.inputTokens ?? 0), 0),
  output: instances.reduce((a, i) => a + (i.vars.extractionMetadata?.outputTokens ?? 0), 0),
  cost: instances.reduce((a, i) => a + (i.vars.extractionMetadata?.costUsd ?? 0), 0),
};
check('every document settled on one route', instances.every((i) => i.straight !== i.review), JSON.stringify(truth));
for (const i of instances)
  if (i.route) {
    const flags = { REQUIRED_MISSING: i.vars.extractionMissingFields ?? [], PATTERN_MISMATCH: i.vars.extractionInvalidFields ?? [], NOT_ALLOWED_VALUE: i.vars.extractionInvalidFields ?? [] };
    const reasonsOk = Object.entries(i.reasons ?? {}).every(([field, why]) => flags[why]?.includes(field));
    const routeOk = i.route === 'ready' ? i.straight : i.route === 'failed' ? i.code !== null : i.review && !i.code;
    check(`${i.name}: ${i.route}${i.error ? ' ' + i.error : ''}${Object.keys(i.reasons ?? {}).length ? ' ' + JSON.stringify(i.reasons) : ''}`,
      routeOk && i.code === i.error && reasonsOk,
      i.code ? String(i.vars.extractionError).slice(0, 60) : !routeOk || !reasonsOk ? `got ${i.path.slice(-1)[0]}, missing ${JSON.stringify(i.vars.extractionMissingFields)}, invalid ${JSON.stringify(i.vars.extractionInvalidFields)}, low ${JSON.stringify(i.vars.extractionLowConfidenceFields)}` : '');
  } else console.log(`  info  ${i.name}: no promise (${i.tests}) -> ${i.path.slice(-1)[0]}, ${JSON.stringify(i.vars.extractedData ?? {})}`);
check('tokens are split into input and output', truth.input > 0 && truth.output > 0 && instances.every((i) => !i.vars.extractionMetadata
  || i.vars.extractionMetadata.inputTokens + i.vars.extractionMetadata.outputTokens === i.vars.extractionMetadata.tokenUsage));
check('failed runs used no tokens', instances.filter((i) => i.code).every((i) => !i.vars.extractionMetadata));
const priced = truth.input * PRICE.input / 1e6 + truth.output * PRICE.output / 1e6;
check('cost = tokens x list price (recomputed here)', near(truth.cost, priced, 1e-5), `$${truth.cost.toFixed(6)} vs $${priced.toFixed(6)}`);

console.log('\n4. layer 1: what the services emit');
const conn = scrape('leo-idp-connector:8080');
const L1 = {
  runs: sumOf(conn, 'leo_idp_extractions_total', { template_id: T }),
  failed: sumOf(conn, 'leo_idp_extractions_total', { template_id: T, outcome: 'failed' }),
  retries: sumOf(conn, 'leo_idp_extractions_total', { template_id: T, attempt: 'retry' }),
  input: sumOf(conn, 'leo_idp_tokens_total', { template_id: T, kind: 'input' }),
  output: sumOf(conn, 'leo_idp_tokens_total', { template_id: T, kind: 'output' }),
  cost: sumOf(conn, 'leo_idp_cost_usd_total', { template_id: T }),
};
const labels = conn.find((r) => r.labels.template_id === T)?.labels ?? {};
check('labels: template id and version from the task headers, source runtime', labels.template_version === '1' && labels.source === 'runtime' && labels.model === 'gpt-4.1');
check('runs', L1.runs === truth.runs, `${L1.runs} = ${truth.runs}`);
check('failed runs', L1.failed === truth.failed, `${L1.failed} = ${truth.failed}`);
check('no retries counted as documents', L1.retries === 0);
for (const [code, n] of Object.entries(truth.byCode))
  check(`failed runs with error ${code}`, sumOf(conn, 'leo_idp_extractions_total', { template_id: T, error: code }) === n, String(n));
check('input and output tokens', L1.input === truth.input && L1.output === truth.output, `${L1.input}/${L1.output}`);
check('cost', near(L1.cost, truth.cost, 1e-5), `$${L1.cost.toFixed(6)}`);
let hub, L1stp;
for (let i = 0; i < 20; i++) { // the hub refreshes STP from the engine every minute
  hub = scrape('leo-idp-hub:8081');
  L1stp = { straight: sumOf(hub, 'leo_idp_process_documents', { template_id: T, route: 'straight_through' }),
    review: sumOf(hub, 'leo_idp_process_documents', { template_id: T, route: 'review' }),
    failed: sumOf(hub, 'leo_idp_process_documents', { template_id: T, route: 'extraction_failed' }) };
  if (L1stp.straight + L1stp.review === truth.straight + truth.review) break;
  await sleep(5000);
}
check('STP documents from the engine (hub)', L1stp.straight === truth.straight && L1stp.review === truth.review && L1stp.failed === truth.hubFailed,
  `straight ${L1stp.straight}, review ${L1stp.review} (of which failed ${L1stp.failed})`);

console.log('\n5. layer 2: Prometheus stored the same');
const sel = (m, extra = '') => `sum(${m}{template_id="${T}"${extra}})`;
let L2;
for (let i = 0; i < 12; i++) { // scrape interval 15s
  L2 = { runs: await prom(sel('leo_idp_extractions_total')), failed: await prom(sel('leo_idp_extractions_total', ',outcome="failed"')),
    input: await prom(sel('leo_idp_tokens_total', ',kind="input"')), output: await prom(sel('leo_idp_tokens_total', ',kind="output"')),
    cost: await prom(sel('leo_idp_cost_usd_total')),
    straight: await prom(sel('leo_idp_process_documents', ',route="straight_through"')), review: await prom(sel('leo_idp_process_documents', ',route="review"')) };
  if (L2.runs === truth.runs && L2.straight + L2.review === truth.straight + truth.review) break;
  await sleep(5000);
}
check('runs and failures', L2.runs === truth.runs && L2.failed === truth.failed, `${L2.runs}, ${L2.failed}`);
for (const [code, n] of Object.entries(truth.byCode))
  check(`failed runs with error ${code}`, (await prom(sel('leo_idp_extractions_total', `,error="${code}"`))) === n, String(n));
check('tokens and cost', L2.input === truth.input && L2.output === truth.output && near(L2.cost, truth.cost, 1e-5));
check('STP documents', L2.straight === truth.straight && L2.review === truth.review, `STP ${(100 * L2.straight / (L2.straight + L2.review)).toFixed(1)}%`);

console.log('\n6. layer 3: the provisioned dashboard shows the same');
const dash = await (await fetch(`${GRAFANA}/api/dashboards/uid/leo-idp-runtime`, { headers: cf })).json();
check('dashboard "Leo IDP runtime" is provisioned', dash.dashboard?.title === 'Leo IDP runtime', `${dash.dashboard?.panels?.length} panels`);
const panelExpr = (title) => dash.dashboard.panels.find((p) => p.title === title).targets[0].expr
  .replaceAll('$template_id', T).replaceAll('$source', 'runtime').replaceAll('$__range', '1h');
const L3 = {
  runs: await grafana(panelExpr('Extractions')), failed: await grafana(panelExpr('Failed runs')), rate: await grafana(panelExpr('Failure rate')),
  stp: await grafana(panelExpr('STP')), tokens: await grafana(panelExpr('Tokens')), cost: await grafana(panelExpr('Cost')),
};
check('Extractions', L3.runs === truth.runs, String(L3.runs));
// per error code: the "Failed runs" stat with the panel's own filter narrowed to one code
for (const [code, n] of Object.entries(truth.byCode))
  check(`failed runs with error ${code}`, (await grafana(panelExpr('Failed runs').replaceAll('outcome="failed"', `outcome="failed", error="${code}"`))) === n, String(n));
check('Failed runs and failure rate', L3.failed === truth.failed && near(L3.rate, truth.failed / truth.runs), `${L3.failed}, ${(100 * L3.rate).toFixed(1)}%`);
check('STP', near(L3.stp, truth.straight / (truth.straight + truth.review)), `${(100 * L3.stp).toFixed(1)}%`);
check('Tokens', L3.tokens === truth.input + truth.output, String(L3.tokens));
check('Cost', near(L3.cost, truth.cost, 1e-5), `$${Number(L3.cost).toFixed(6)}`);

console.log(`\n6b. the failure-rate alert fires: ${truth.failed} of ${truth.runs} runs failed (> 20%)`);
let firing = 0;
for (let i = 0; i < 24 && !firing; i++) { // 15s scrape + 30s rule evaluation
  await sleep(5000);
  firing = await prom(`count(ALERTS{alertname="LeoIdpHighFailureRate", alertstate="firing", template_id="${T}"})`);
}
check('LeoIdpHighFailureRate is firing for this template', firing === 1);
check('and the dashboard shows it', (await grafana(`count(ALERTS{alertname="LeoIdpHighFailureRate", alertstate="firing", template_id="${T}"})`)) === 1);
const lowStp = truth.straight / (truth.straight + truth.review) < 0.5 && truth.straight + truth.review >= 5;
check(`LeoIdpLowStraightThrough is ${lowStp ? 'firing' : 'quiet'} (STP ${(100 * truth.straight / (truth.straight + truth.review)).toFixed(1)}%)`,
  (await prom(`count(ALERTS{alertname="LeoIdpLowStraightThrough", alertstate="firing", template_id="${T}"})`)) === (lowStp ? 1 : 0));

console.log('\n7. cleanup');
await api('DELETE', `/projects/${project.id}`);
check('project deleted (the metrics stay: they are history)', true);
if (process.env.HUB_SYNC_CLIENT_SECRET && version.hubVersionKey) {
  // "Publish to workspace" put a (not shared) version of the template into Camunda Hub: remove that file again
  const t = await (await fetch(KC, { method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'client_credentials', client_id: 'leo-idp-hub-sync', client_secret: process.env.HUB_SYNC_CLIENT_SECRET }) })).json();
  const hub = (path, init = {}) => fetch(`https://camunda-hub.leo6103.com/api/v2${path}`, { ...init, headers: { authorization: `Bearer ${t.access_token}`, ...cf } });
  const hv = await (await hub(`/versions/${version.hubVersionKey}`)).json();
  check('the version went to the workspace only (not shared with the organization)', hv.organizationPublic === false);
  const del = await hub(`/files/${hv.fileKey}`, { method: 'DELETE' });
  check('test template removed from Camunda Hub', [200, 204].includes(del.status), `HTTP ${del.status}`);
}
console.log(`\n${passed} checks passed${process.exitCode ? ', some FAILED' : ''}. Instances ${instances.map((i) => i.key).join(', ')} stay in the cluster (Operate).`);
