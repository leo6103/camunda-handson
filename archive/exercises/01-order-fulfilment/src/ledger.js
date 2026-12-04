// Stand-in for the business database. Camunda never touches this; only workers do.
import { readFileSync, writeFileSync, existsSync, mkdirSync } from 'node:fs';
const FILE = new URL('../state/ledger.json', import.meta.url);
const empty = () => ({ reservations: {}, charges: {}, shipments: {}, outcomes: {}, calls: {} });

export function load() {
  return existsSync(FILE) ? JSON.parse(readFileSync(FILE, 'utf8')) : empty();
}
export function update(fn) {
  mkdirSync(new URL('../state/', import.meta.url), { recursive: true });
  const db = load(); const r = fn(db); writeFileSync(FILE, JSON.stringify(db, null, 2)); return r;
}
export const reset = () => { mkdirSync(new URL('../state/', import.meta.url), { recursive: true }); writeFileSync(FILE, JSON.stringify(empty(), null, 2)); };
export const countCall = (key) => update((db) => (db.calls[key] = (db.calls[key] ?? 0) + 1));
