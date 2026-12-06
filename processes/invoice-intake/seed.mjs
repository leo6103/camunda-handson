// Builds the invoice-intake demo in leo-idp-hub from files in this folder:
//   template.json -> IDP project "Supplier invoice" (fields, rules, model, engine, threshold)
//   corpus.json + samples/ -> its documents, and the expected values of those marked testCase
//   then Validate (real OpenAI calls), Publish to organization, and the minimal process "invoice-intake".
//
//   set -a; . .creds/.env.platform; . .creds/.env.cf-access.camunda-agent; set +a
//   node processes/invoice-intake/seed.mjs [--reset] [--no-validate] [--no-runs]
//
// Unless --no-runs, every corpus document then goes through the process (run.mjs): Review, Runs and Grafana get data.
//
// --reset first deletes EVERY project in leo-idp-hub (with its documents, runs, versions, processes) and every file in
// the Camunda Hub project "Leo IDP Hub" (the files the hub published there). Processes and instances already deployed
// in the cluster stay (Camunda keeps history).
import { readFileSync } from 'node:fs';
import { runCorpus } from './run.mjs';

const BASE = process.env.BASE_URL ?? 'https://camunda-leo-idp-hub.leo6103.com';
const HUB = process.env.HUB_URL ?? 'https://camunda-hub.leo6103.com';
const KC = process.env.KEYCLOAK_URL ?? 'https://camunda-auth.leo6103.com/auth/realms/camunda-platform/protocol/openid-connect/token';
const cf = { 'CF-Access-Client-Id': process.env.CF_ACCESS_CLIENT_ID, 'CF-Access-Client-Secret': process.env.CF_ACCESS_CLIENT_SECRET };
const here = (f) => new URL(f, import.meta.url);
const args = new Set(process.argv.slice(2));

async function token(clientId, secret) {
  const r = await fetch(KC, { method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'client_credentials', client_id: clientId, client_secret: secret }) });
  if (!r.ok) throw new Error(`token ${clientId}: ${r.status}`);
  return (await r.json()).access_token;
}
const bearer = await token('leo-idp-hub-e2e', process.env.LEO_IDP_HUB_E2E_SECRET);
async function api(method, path, body) {
  const headers = { authorization: `Bearer ${bearer}`, ...cf };
  let payload = body;
  if (body && !(body instanceof FormData)) { headers['content-type'] = 'application/json'; payload = JSON.stringify(body); }
  const res = await fetch(BASE + '/api' + path, { method, headers, body: payload });
  const text = await res.text();
  if (!res.ok) throw new Error(`${method} ${path} -> ${res.status}: ${text.slice(0, 300)}`);
  return text ? JSON.parse(text) : null;
}

if (args.has('--reset')) {
  console.log('reset');
  for (const p of await api('GET', '/projects')) {
    await api('DELETE', `/projects/${p.id}`);
    console.log(`  deleted leo-idp-hub project "${p.name}"`);
  }
  if (process.env.HUB_SYNC_CLIENT_SECRET) {
    const t = await token('leo-idp-hub-sync', process.env.HUB_SYNC_CLIENT_SECRET);
    const hub = (path, init = {}) => fetch(`${HUB}/api/v2${path}`, { ...init, headers: { authorization: `Bearer ${t}`, 'content-type': 'application/json', ...cf } });
    const projects = await (await hub('/projects/search', { method: 'POST', body: JSON.stringify({ filter: { name: 'Leo IDP Hub' } }) })).json();
    for (const hp of projects.items ?? []) {
      const files = await (await hub('/files/search', { method: 'POST', body: JSON.stringify({ filter: { projectKey: hp.projectKey } }) })).json();
      for (const f of files.items ?? []) {
        const r = await hub(`/files/${f.fileKey}`, { method: 'DELETE' });
        console.log(`  deleted Camunda Hub file "${f.name}" (HTTP ${r.status})`);
      }
    }
  } else console.log('  skip Camunda Hub files (set HUB_SYNC_CLIENT_SECRET)');
}

const tpl = JSON.parse(readFileSync(here('template.json')));
const corpus = JSON.parse(readFileSync(here('corpus.json'))).documents;
console.log(`\nproject "${tpl.name}"`);
const project = await api('POST', '/projects', { name: tpl.name, description: tpl.description, modelId: tpl.modelId,
  extractorType: tpl.extractorType, confidenceThreshold: tpl.confidenceThreshold });
await api('PUT', `/projects/${project.id}/fields`, { fields: tpl.fields });
console.log(`  ${tpl.fields.length} fields: ${tpl.fields.map((f) => f.name).join(', ')}`);

for (const d of corpus) {
  const f = new FormData();
  f.append('file', new Blob([readFileSync(here(`samples/${d.file}`))], { type: d.contentType }), d.file);
  const doc = await api('POST', `/projects/${project.id}/documents`, f);
  if (d.testCase && d.expected) await api('PUT', `/documents/${doc.id}/test-case`, d.expected);
  console.log(`  ${d.testCase ? 'test case' : 'document '}  ${d.file}`);
}

let accuracy = null;
if (!args.has('--no-validate')) {
  const v = await api('POST', `/projects/${project.id}/validate`);
  accuracy = v.accuracy;
  console.log(`\nvalidate: ${v.fieldsPassed}/${v.fieldsChecked} fields match (${(100 * v.accuracy).toFixed(1)}%), ${v.totalTokens} tokens`);
  for (const c of v.cases) {
    const bad = c.checks.filter((x) => !x.passed);
    if (bad.length) console.log(`  ${c.fileName}: ${bad.map((x) => `${x.field} got ${JSON.stringify(x.actual)} expected ${JSON.stringify(x.expected)}`).join('; ')}`);
  }
}

const version = await api('POST', `/projects/${project.id}/versions`, { accuracy, scope: 'ORGANIZATION' });
console.log(`\npublished v${version.version} (${version.templateId}) to the organization${version.hubVersionKey ? ': in Camunda Hub' : version.hubError ? `, Hub failed: ${version.hubError}` : ''}`);
const proc = await api('POST', `/versions/${version.id}/processes`, { processId: 'invoice-intake', processName: 'Supplier invoice intake', layout: 'MINIMAL' });
console.log(`process invoice-intake v${proc.processVersion} deployed (minimal: extract -> Data ready | Needs a check | Extraction failed)`);
if (!args.has('--no-runs')) await runCorpus();
console.log(`\n${BASE}/projects/${project.id}`);
