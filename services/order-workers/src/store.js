// Stand-in for the business database. The point it exists to make: Camunda holds the state of the
// *flow*, never the state of the *business*. Charges, reservations and shipments live here, keyed by
// an idempotency key, because Camunda delivers every job AT LEAST once.
import { readFileSync, writeFileSync, renameSync, mkdirSync } from 'node:fs';
import { dirname } from 'node:path';
import { config } from './config.js';

const EMPTY = { stock: { 'SKU-1': 10, 'SKU-2': 3, 'SKU-OOS': 0 }, reservations: {}, charges: {}, shipments: {}, notifications: {}, outcomes: {} };

let db = null;

function read() {
  if (db) return db;
  try {
    db = { ...structuredClone(EMPTY), ...JSON.parse(readFileSync(config.statePath, 'utf8')) };
  } catch {
    db = structuredClone(EMPTY);
  }
  return db;
}

// Write to a temp file and rename: a crash mid-write leaves the old ledger intact rather than a
// half-written one. Single process, so no lock is needed; a second replica would need a real DB.
function flush() {
  mkdirSync(dirname(config.statePath), { recursive: true });
  const tmp = `${config.statePath}.tmp`;
  writeFileSync(tmp, JSON.stringify(db, null, 2));
  renameSync(tmp, config.statePath);
}

export const load = () => structuredClone(read());

export function update(fn) {
  const out = fn(read());
  flush();
  return out;
}

/**
 * Run `fn` once per idempotency key, ever. A redelivered job gets the first result back
 * and performs no new side effect.
 * @returns {{value: any, fresh: boolean}}
 */
export function once(bucket, idempotencyKey, fn) {
  const current = read();
  current[bucket] ??= {};
  if (current[bucket][idempotencyKey]) return { value: current[bucket][idempotencyKey], fresh: false };
  const value = fn();
  update((d) => { d[bucket] ??= {}; d[bucket][idempotencyKey] = value; });
  return { value, fresh: true };
}
