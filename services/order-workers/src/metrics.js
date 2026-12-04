// Prometheus text exposition, hand-rolled so the image stays dependency-free.
import { createServer } from 'node:http';
import { config } from './config.js';

const counters = new Map(); // "name|type" -> number
const gauges = new Map();

const key = (name, labels) => `${name}|${labels.type ?? ''}`;
export const inc = (name, labels = {}, by = 1) => counters.set(key(name, labels), (counters.get(key(name, labels)) ?? 0) + by);
export const addGauge = (name, labels = {}, by = 1) => gauges.set(key(name, labels), (gauges.get(key(name, labels)) ?? 0) + by);

const HELP = {
  camunda_jobs_activated_total: ['counter', 'Jobs handed to this worker by the broker'],
  camunda_jobs_completed_total: ['counter', 'Jobs completed successfully'],
  camunda_jobs_failed_total: ['counter', 'Jobs reported back as failed (retry or incident)'],
  camunda_jobs_bpmn_error_total: ['counter', 'Jobs that raised a BPMN error'],
  camunda_poll_errors_total: ['counter', 'Activation requests that errored'],
  camunda_jobs_in_flight: ['gauge', 'Jobs currently being handled'],
};

export function render() {
  const lines = [];
  const emit = (map, kind) => {
    const byName = new Map();
    for (const [k, v] of map) {
      const [name, type] = k.split('|');
      byName.set(name, [...(byName.get(name) ?? []), [type, v]]);
    }
    for (const [name, rows] of byName) {
      const [, help] = HELP[name] ?? [kind, name];
      lines.push(`# HELP ${name} ${help}`, `# TYPE ${name} ${kind}`);
      for (const [type, v] of rows) lines.push(type ? `${name}{type="${type}"} ${v}` : `${name} ${v}`);
    }
  };
  emit(counters, 'counter');
  emit(gauges, 'gauge');
  return lines.join('\n') + '\n';
}

export function startMetricsServer({ isHealthy }) {
  const server = createServer((req, res) => {
    if (req.url === '/metrics') {
      res.writeHead(200, { 'content-type': 'text/plain; version=0.0.4' }).end(render());
    } else if (req.url === '/health' || req.url === '/') {
      const ok = isHealthy();
      res.writeHead(ok ? 200 : 503, { 'content-type': 'application/json' }).end(JSON.stringify({ status: ok ? 'ok' : 'degraded' }));
    } else {
      res.writeHead(404).end();
    }
  });
  server.listen(config.metricsPort, config.metricsHost);
  return server;
}
