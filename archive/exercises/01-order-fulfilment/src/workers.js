import { startWorker, NO_ACK } from './zeebe.js';
import { update, load, countCall } from './ledger.js';
import { runAgent } from './agent.js';

const log = (...a) => console.log('  ·', ...a);
const lostAck = new Set(); // orders whose first charge ack we already "lost"

export function startAll() {
  const stops = [];

  // Idempotent by design: Camunda delivers jobs AT LEAST once, so every handler must tolerate a repeat.
  stops.push(startWorker('reserve-inventory', async (job) => {
    const { orderId, items, simulateFlakyInventory } = job.variables;
    if (simulateFlakyInventory && countCall(`reserve:${orderId}`) === 1) {
      log(`reserve ${orderId}: inventory service timeout (retries left ${job.retries}) -> failJob, Camunda retries`);
      throw new Error('inventory service timeout');
    }
    update((db) => { db.reservations[orderId] ??= items; });
    log(`reserve ${orderId}: ok`);
    return { reserved: true };
  }));

  stops.push(startWorker('charge-payment', async (job) => {
    const { orderId, amount, cardToken, simulateLostAck } = job.variables;
    if (cardToken === 'tok_declined') {
      log(`charge ${orderId}: card declined -> BPMN error PAYMENT_DECLINED`);
      return { bpmnError: { code: 'PAYMENT_DECLINED', message: 'card declined' } };
    }
    const key = `charge:${orderId}`; // idempotency key
    countCall(`delivered:${key}`);
    const already = load().charges[key];
    if (already) log(`charge ${orderId}: redelivered, already charged ${already.amount} -> NOT charging again`);
    else { update((db) => { db.charges[key] = { amount, at: new Date().toISOString() }; }); log(`charge ${orderId}: charged ${amount}`); }
    if (simulateLostAck && !lostAck.has(orderId)) {
      lostAck.add(orderId);
      log(`charge ${orderId}: worker "crashes" before completing the job -> lease expires, Camunda redelivers`);
      return NO_ACK;
    }
    return { chargeId: key };
  }));

  stops.push(startWorker('ship-order', async (job) => {
    const { orderId } = job.variables;
    update((db) => { db.shipments[orderId] ??= { at: new Date().toISOString() }; db.outcomes[orderId] = 'FULFILLED'; });
    log(`ship ${orderId}: shipped`);
    return { outcome: 'FULFILLED' };
  }));

  stops.push(startWorker('release-inventory', async (job) => {
    const { orderId } = job.variables;
    update((db) => { delete db.reservations[orderId]; db.outcomes[orderId] = 'CANCELLED'; });
    log(`release ${orderId}: stock released (compensation)`);
    return { outcome: 'CANCELLED' };
  }));

  stops.push(startWorker('ai-risk-review', async (job) => {
    const { orderId, customerId, amount } = job.variables;
    const r = runAgent({ orderId, customerId, amount });
    log(`agent ${orderId}: ${r.trace.map((t) => t.tool ?? 'final').join(' -> ')} => risk ${r.riskScore}, advises "${r.recommendation}"`);
    return { riskScore: r.riskScore, agentRecommendation: r.recommendation, agentTrace: r.trace };
  }));

  return () => stops.forEach((s) => s());
}
