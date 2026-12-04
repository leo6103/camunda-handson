// Camunda 8 REST API v2 client. No dependencies: Node 22 fetch only.
// Grown out of projects/01-order-fulfilment/src/zeebe.js, which only spoke to an unauthenticated
// local cluster. The additions here are the ones a deployed worker actually needs:
// pluggable auth (basic / OAuth client_credentials with a cached token), retry with jittered
// backoff on transient failures, and abortable requests so shutdown is not stuck on a long poll.
import { config } from './config.js';

class AuthProvider {
  #token = null;
  #expiresAt = 0;
  #inFlight = null;

  async header() {
    if (config.auth === 'none') return {};
    if (config.auth === 'basic') {
      const b64 = Buffer.from(`${config.basic.username}:${config.basic.password}`).toString('base64');
      return { authorization: `Basic ${b64}` };
    }
    return { authorization: `Bearer ${await this.#accessToken()}` };
  }

  // Refresh 60s early so a token never expires mid-request. Concurrent callers share one refresh.
  async #accessToken() {
    if (this.#token && Date.now() < this.#expiresAt - 60_000) return this.#token;
    this.#inFlight ??= this.#fetchToken().finally(() => { this.#inFlight = null; });
    return this.#inFlight;
  }

  async #fetchToken() {
    const { url, clientId, clientSecret, audience, scope } = config.oauth;
    const body = new URLSearchParams({ grant_type: 'client_credentials', client_id: clientId, client_secret: clientSecret });
    if (audience) body.set('audience', audience);
    if (scope) body.set('scope', scope);
    const res = await fetch(url, { method: 'POST', headers: { 'content-type': 'application/x-www-form-urlencoded' }, body });
    if (!res.ok) throw new Error(`oauth token request failed: ${res.status} ${(await res.text()).slice(0, 200)}`);
    const data = await res.json();
    this.#token = data.access_token;
    this.#expiresAt = Date.now() + (data.expires_in ?? 300) * 1000;
    return this.#token;
  }

  // Force a refresh after a 401: the token may have been revoked before it expired.
  invalidate() { this.#token = null; this.#expiresAt = 0; }
}

export const auth = new AuthProvider();

export class CamundaError extends Error {
  constructor(method, path, status, body) {
    super(`${method} ${path} -> ${status}: ${String(body).slice(0, 300)}`);
    this.name = 'CamundaError';
    this.status = status;
  }
}

const RETRYABLE = new Set([408, 429, 500, 502, 503, 504]);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
// Full jitter: without it, every worker that got rate-limited retries in lockstep.
const backoff = (attempt) => Math.round(Math.random() * Math.min(8000, 250 * 2 ** attempt));

/**
 * One REST call, with retries on transient failures.
 * @param {AbortSignal} [signal] aborting is how the poll loop unblocks on shutdown.
 */
export async function call(method, path, body, { signal, retries = 4 } = {}) {
  let lastErr;
  for (let attempt = 0; attempt <= retries; attempt++) {
    if (attempt > 0) await sleep(backoff(attempt));
    try {
      const isForm = body instanceof FormData;
      const res = await fetch(config.restUrl + path, {
        method,
        headers: { ...(await auth.header()), ...(body && !isForm ? { 'content-type': 'application/json' } : {}) },
        body: isForm ? body : body ? JSON.stringify(body) : undefined,
        signal,
      });
      const text = await res.text();
      if (res.ok) return text ? JSON.parse(text) : null;
      if (res.status === 401 && config.auth === 'oauth') auth.invalidate();
      const err = new CamundaError(method, path, res.status, text);
      if (!RETRYABLE.has(res.status) && res.status !== 401) throw err;
      lastErr = err;
    } catch (err) {
      if (err.name === 'AbortError') throw err;
      if (err instanceof CamundaError && !RETRYABLE.has(err.status) && err.status !== 401) throw err;
      lastErr = err; // network-level failure: worth another go
    }
  }
  throw lastErr;
}

export const deploy = (filename, xml) => {
  const form = new FormData();
  form.append('resources', new Blob([xml], { type: 'text/xml' }), filename);
  return call('POST', '/deployments', form);
};

export const createInstance = (processDefinitionId, variables) =>
  call('POST', '/process-instances', { processDefinitionId, variables });

export const activateJobs = (type, { signal } = {}) =>
  call('POST', '/jobs/activation', {
    type,
    timeout: config.jobTimeoutMs,
    maxJobsToActivate: config.maxJobs,
    requestTimeout: config.pollTimeoutMs,
    worker: config.workerName,
  }, { signal, retries: 0 }); // the loop owns retrying a poll; don't double-retry inside a long poll

export const completeJob = (jobKey, variables = {}) => call('POST', `/jobs/${jobKey}/completion`, { variables });
export const failJob = (jobKey, { retries, retryBackOff = 0, errorMessage }) =>
  call('POST', `/jobs/${jobKey}/failure`, { retries, retryBackOff, errorMessage });
export const throwJobError = (jobKey, errorCode, errorMessage, variables = {}) =>
  call('POST', `/jobs/${jobKey}/error`, { errorCode, errorMessage, variables });

export const searchInstances = (filter) => call('POST', '/process-instances/search', { filter });
export const searchIncidents = (filter) => call('POST', '/incidents/search', { filter });
export const topology = () => call('GET', '/topology', undefined, { retries: 1 });
