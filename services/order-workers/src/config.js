import { hostname } from 'node:os';

const num = (v, d) => (v === undefined || v === '' ? d : Number(v));
const req = (name) => {
  const v = process.env[name];
  if (!v) throw new Error(`missing required env ${name}`);
  return v;
};

// `auth` decides how every REST call is authenticated:
//   none   - local dev cluster started with CAMUNDA_SECURITY_AUTHENTICATION_UNPROTECTEDAPI=true
//   basic  - self-managed cluster with the default BASIC authentication method
//   oauth  - client_credentials (Camunda SaaS, or self-managed behind an OIDC provider)
export const config = {
  restUrl: (process.env.CAMUNDA_REST_URL ?? 'http://localhost:8080/v2').replace(/\/+$/, ''),
  auth: (process.env.CAMUNDA_AUTH ?? 'none').toLowerCase(),
  basic: { username: process.env.CAMUNDA_USERNAME ?? '', password: process.env.CAMUNDA_PASSWORD ?? '' },
  oauth: {
    url: process.env.CAMUNDA_OAUTH_URL ?? '',
    clientId: process.env.CAMUNDA_CLIENT_ID ?? '',
    clientSecret: process.env.CAMUNDA_CLIENT_SECRET ?? '',
    audience: process.env.CAMUNDA_TOKEN_AUDIENCE ?? 'zeebe.camunda.io',
    scope: process.env.CAMUNDA_TOKEN_SCOPE ?? '',
  },

  processId: process.env.PROCESS_ID ?? 'Process_03mf8xx',

  workerName: process.env.WORKER_NAME ?? `order-workers-${hostname()}`,
  maxJobs: num(process.env.WORKER_MAX_JOBS, 10),
  // How long Zeebe reserves a job for this worker. Exceed it and the job is handed to someone else.
  jobTimeoutMs: num(process.env.WORKER_JOB_TIMEOUT_MS, 30_000),
  // Long-poll window: the activation request parks on the broker until a job shows up or this elapses.
  pollTimeoutMs: num(process.env.WORKER_POLL_TIMEOUT_MS, 20_000),
  shutdownGraceMs: num(process.env.WORKER_SHUTDOWN_GRACE_MS, 25_000),

  statePath: process.env.STATE_PATH ?? new URL('../state/ledger.json', import.meta.url).pathname,
  metricsPort: num(process.env.METRICS_PORT, 9464),
  metricsHost: process.env.METRICS_HOST ?? '0.0.0.0',
};

export function validateConfig(c = config) {
  if (!['none', 'basic', 'oauth'].includes(c.auth)) throw new Error(`CAMUNDA_AUTH must be none|basic|oauth, got "${c.auth}"`);
  if (c.auth === 'basic' && (!c.basic.username || !c.basic.password)) {
    throw new Error('CAMUNDA_AUTH=basic needs CAMUNDA_USERNAME and CAMUNDA_PASSWORD');
  }
  if (c.auth === 'oauth') { req('CAMUNDA_OAUTH_URL'); req('CAMUNDA_CLIENT_ID'); req('CAMUNDA_CLIENT_SECRET'); }
  if (c.jobTimeoutMs <= c.pollTimeoutMs) {
    throw new Error('WORKER_JOB_TIMEOUT_MS must exceed WORKER_POLL_TIMEOUT_MS, otherwise jobs expire while still being handled');
  }
  return c;
}

// Never log the whole config: it carries a password or a client secret.
export const describeConfig = (c = config) =>
  `rest=${c.restUrl} auth=${c.auth}${c.auth === 'basic' ? ` user=${c.basic.username}` : ''}` +
  `${c.auth === 'oauth' ? ` clientId=${c.oauth.clientId}` : ''} worker=${c.workerName} maxJobs=${c.maxJobs}`;
