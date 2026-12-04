// The six service tasks of Process_03mf8xx. Business logic is simulated, the failure semantics are real.
//
// Every handler is idempotent, because Camunda guarantees AT-LEAST-ONCE delivery: if a worker dies
// after doing the work but before acknowledging, the same job comes back. The idempotency key is
// always `<step>:<orderId>` and lives in the ledger (src/store.js), never in Camunda.
import { once, update, load } from './store.js';
import { NO_ACK, fatal } from './worker-runtime.js';
import { log } from './log.js';

const crashedOnce = new Set(); // in-memory on purpose: a restart clears it, so the demo is repeatable

export const handlers = {
  // Rejects malformed orders outright. No retry can fix a missing amount, so it parks an incident
  // instead of burning three attempts — then you fix the variable in Operate and retry.
  'validate-order': async (job) => {
    const { orderId, amount, items } = job.variables ?? {};
    const missing = [
      !orderId && 'orderId',
      amount === undefined && 'amount',
      !Array.isArray(items) && 'items',
    ].filter(Boolean);
    if (missing.length) return fatal(`order is missing: ${missing.join(', ')}`);
    if (typeof amount !== 'number' || amount <= 0) return fatal(`amount must be a positive number, got ${JSON.stringify(amount)}`);

    log.info('order validated', { orderId, amount });
    return { validatedAt: new Date().toISOString(), orderTotal: amount };
  },

  // MUST return `inStock`: Gateway_InStock routes on `=inStock = false`, and a missing variable
  // would make the FEEL expression fail and raise an incident at the gateway.
  'check-inventory': async (job) => {
    const { orderId, items = [], inStock: forced } = job.variables ?? {};
    if (typeof forced === 'boolean') {
      log.info('inventory forced by input variable', { orderId, inStock: forced });
      return { inStock: forced, reservationId: forced ? `res-${orderId}` : null };
    }

    const db = load();
    const shortfalls = items.filter((i) => (db.stock[i.sku] ?? 0) < (i.quantity ?? 1));
    const inStock = shortfalls.length === 0;
    if (inStock) {
      // Reserving stock is a side effect, so it goes through the idempotency ledger too.
      const { value, fresh } = once('reservations', `reserve:${orderId}`, () => {
        update((d) => { for (const i of items) d.stock[i.sku] = (d.stock[i.sku] ?? 0) - (i.quantity ?? 1); });
        return { items, at: new Date().toISOString() };
      });
      log.info(fresh ? 'stock reserved' : 'stock already reserved (redelivered job)', { orderId, items: value.items.length });
    } else {
      log.info('out of stock', { orderId, skus: shortfalls.map((i) => i.sku) });
    }
    return { inStock, reservationId: inStock ? `res-${orderId}` : null };
  },

  // The one that would really hurt if it ran twice.
  'process-payment': async (job) => {
    const { orderId, amount, simulateLostAck } = job.variables ?? {};
    const { value, fresh } = once('charges', `charge:${orderId}`, () => ({
      chargeId: `ch_${orderId}_${Date.now()}`, amount, at: new Date().toISOString(),
    }));

    if (fresh) log.info('card charged', { orderId, amount, chargeId: value.chargeId });
    else log.warn('job redelivered — already charged, NOT charging again', { orderId, chargeId: value.chargeId, amount: value.amount });

    // Simulate the nastiest case: the money moved, then the worker died before telling Camunda.
    if (simulateLostAck && !crashedOnce.has(orderId)) {
      crashedOnce.add(orderId);
      return NO_ACK;
    }
    return { chargeId: value.chargeId, paidAmount: value.amount };
  },

  'ship-order': async (job) => {
    const { orderId } = job.variables ?? {};
    const { value, fresh } = once('shipments', `ship:${orderId}`, () => ({
      trackingId: `trk_${Math.random().toString(36).slice(2, 10)}`, at: new Date().toISOString(),
    }));
    update((d) => { d.outcomes[orderId] = 'FULFILLED'; });
    log.info(fresh ? 'order shipped' : 'already shipped (redelivered job)', { orderId, trackingId: value.trackingId });
    return { trackingId: value.trackingId, shippedAt: value.at };
  },

  'send-confirmation': async (job) => {
    const { orderId, customerId } = job.variables ?? {};
    const { fresh } = once('notifications', `confirm:${orderId}`, () => ({ channel: 'email', at: new Date().toISOString() }));
    log.info(fresh ? 'confirmation sent' : 'confirmation already sent (redelivered job)', { orderId, customerId });
    return { confirmationSent: true };
  },

  'notify-out-of-stock': async (job) => {
    const { orderId, customerId } = job.variables ?? {};
    const { fresh } = once('notifications', `oos:${orderId}`, () => ({ channel: 'email', at: new Date().toISOString() }));
    update((d) => { d.outcomes[orderId] = 'CANCELLED'; });
    log.info(fresh ? 'out-of-stock notice sent' : 'notice already sent (redelivered job)', { orderId, customerId });
    return { cancelledReason: 'OUT_OF_STOCK', notified: true };
  },
};
