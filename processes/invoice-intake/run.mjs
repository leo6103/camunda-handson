// Sends documents through the deployed process "invoice-intake", the way a business system would, via leo-idp-hub
// (so the hub tracks each instance: the flagged ones land in its Review tab, all of them in Runs and in Grafana).
//
//   set -a; . .creds/.env.platform; . .creds/.env.cf-access.camunda-agent; set +a
//   node processes/invoice-intake/run.mjs                  # every document of corpus.json
//   node processes/invoice-intake/run.mjs tyrell cyberdyne # only files whose name contains one of these
//
// Real OpenAI calls for the documents with text (about $0.002 each).
import { readFileSync } from 'node:fs';

const BASE = process.env.BASE_URL ?? 'https://camunda-leo-idp-hub.leo6103.com';
const KC = process.env.KEYCLOAK_URL ?? 'https://camunda-auth.leo6103.com/auth/realms/camunda-platform/protocol/openid-connect/token';
const here = (f) => new URL(f, import.meta.url);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export async function runCorpus(filters = []) {
  const r = await fetch(KC, { method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams({ grant_type: 'client_credentials', client_id: 'leo-idp-hub-e2e', client_secret: process.env.LEO_IDP_HUB_E2E_SECRET }) });
  const bearer = (await r.json()).access_token;
  const api = async (method, path, body) => {
    const res = await fetch(BASE + '/api' + path, { method, headers: { authorization: `Bearer ${bearer}` }, body });
    const text = await res.text();
    if (!res.ok) throw new Error(`${method} ${path} -> ${res.status}: ${text.slice(0, 200)}`);
    return text ? JSON.parse(text) : null;
  };
  const tpl = JSON.parse(readFileSync(here('template.json')));
  const project = (await api('GET', '/projects')).find((p) => p.name === tpl.name);
  if (!project) throw new Error(`no project "${tpl.name}": run seed.mjs first`);
  const proc = (await api('GET', `/projects/${project.id}/processes`)).find((p) => p.processId === 'invoice-intake');
  if (!proc) throw new Error('process invoice-intake not found: run seed.mjs first');
  const docs = JSON.parse(readFileSync(here('corpus.json'))).documents
    .filter((d) => !filters.length || filters.some((f) => d.file.includes(f)));

  console.log(`\nrunning ${docs.length} document(s) through invoice-intake`);
  const started = [];
  for (const d of docs) {
    const f = new FormData();
    f.append('file', new Blob([readFileSync(here(`samples/${d.file}`))], { type: d.contentType }), d.file);
    started.push({ d, key: (await api('POST', `/processes/${proc.id}/instances`, f)).processInstanceKey });
  }
  for (const s of started) {
    let inst;
    for (let i = 0; i < 40; i++) {
      inst = await api('GET', `/instances/${s.key}`);
      if (inst.state !== 'ACTIVE') break;
      await sleep(2000);
    }
    const end = inst.elements.filter((e) => e.id.startsWith('End_')).map((e) => e.name)[0] ?? inst.state;
    const why = inst.variables.extractionErrorCode ?? [...(inst.variables.extractionMissingFields ?? []), ...(inst.variables.extractionInvalidFields ?? []),
      ...(inst.variables.extractionLowConfidenceFields ?? [])].join(', ');
    console.log(`  ${s.d.file.padEnd(34)} ${end.padEnd(18)} ${why}`);
  }
  const queue = await api('GET', `/projects/${project.id}/review`);
  console.log(`\nreview queue: ${queue.length} document(s) waiting`);
}

if (import.meta.url === `file://${process.argv[1]}`) await runCorpus(process.argv.slice(2));
