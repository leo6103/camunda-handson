import { readFileSync } from 'node:fs';
import * as z from './zeebe.js';
import { startAll } from './workers.js';
import { reset, load } from './ledger.js';

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const until = async (fn, ms = 40000) => { const t = Date.now(); while (Date.now() - t < ms) { const v = await fn(); if (v) return v; await sleep(700); } throw new Error('timeout'); };

reset();
console.log('1) deploy BPMN');
const dep = await z.deploy('order.bpmn', readFileSync(new URL('../bpmn/order.bpmn', import.meta.url)));
console.log('   deployed:', JSON.stringify(dep.deployments?.[0]?.processDefinition?.processDefinitionId ?? dep).slice(0, 80));
const stop = startAll();

const scenarios = [
  ['A  small order; flaky inventory + lost ack (retry + idempotency)', { orderId: 'A', customerId: 'cust_trusted', amount: 120, items: ['sku-1'], cardToken: 'tok_ok', simulateFlakyInventory: true, simulateLostAck: true }],
  ['B  card declined (BPMN error -> compensation)', { orderId: 'B', customerId: 'cust_trusted', amount: 80, items: ['sku-2'], cardToken: 'tok_declined' }],
  ['C  high value, trusted customer (agent advises approve, human approves)', { orderId: 'C', customerId: 'cust_trusted', amount: 2500, items: ['sku-3'], cardToken: 'tok_ok' }, true],
  ['D  high value, risky customer (agent advises reject, human rejects)', { orderId: 'D', customerId: 'cust_risky', amount: 3000, items: ['sku-4'], cardToken: 'tok_ok' }, false],
];

async function runScenario([title, vars, humanApproves]) {
  console.log(`\n== ${title}`);
  const inst = await z.createInstance('order-fulfilment', vars);
  const key = inst.processInstanceKey;
  if (humanApproves !== undefined) {
    const task = await until(async () => (await z.searchUserTasks({ processInstanceKey: key, state: 'CREATED' })).items?.[0]);
    console.log(`  · human task ${task.userTaskKey} created; reviewer ${humanApproves ? 'approves' : 'rejects'}`);
    await z.completeUserTask(task.userTaskKey, { approved: humanApproves });
  }
  await until(async () => (await z.searchInstances({ processInstanceKey: key })).items?.[0]?.state === 'COMPLETED');
  console.log(`  => instance ${key} COMPLETED, outcome ${load().outcomes[vars.orderId]}`);
}
for (const s of scenarios) await runScenario(s);

console.log('\n== E  bug: order without `amount` (FEEL error -> incident, instance stays alive)');
const bad = await z.createInstance('order-fulfilment', { orderId: 'E', customerId: 'cust_trusted', items: ['sku-5'], cardToken: 'tok_ok' });
const inc = await until(async () => (await z.searchIncidents({ processInstanceKey: bad.processInstanceKey })).items?.[0]);
console.log(`  => incident on "${inc.elementId}": ${inc.errorMessage?.slice(0, 160)}`);
console.log('     open Operate -> http://localhost:8080/operate (demo/demo) to inspect, fix variable, retry.');

const db = load();
console.log('\nLedger check (business DB):');
console.log('  job deliveries vs actual charges:', Object.keys(db.charges).map((k) => `${k} delivered ${db.calls['delivered:' + k]}x, charged 1x`).join(' | '));
console.log('  outcomes:', JSON.stringify(db.outcomes));
stop(); await sleep(200); process.exit(0);
