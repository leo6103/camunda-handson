// Minimal Camunda 8 REST (/v2) client. No dependencies: Node 22 fetch only.
const BASE = process.env.CAMUNDA_REST ?? 'http://localhost:8080/v2';

async function call(method, path, body) {
  const res = await fetch(BASE + path, {
    method,
    headers: body && !(body instanceof FormData) ? { 'content-type': 'application/json' } : undefined,
    body: body instanceof FormData ? body : body ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  const data = text ? JSON.parse(text) : null;
  if (!res.ok) throw Object.assign(new Error(`${method} ${path} -> ${res.status}: ${text.slice(0, 300)}`), { status: res.status });
  return data;
}

export const deploy = async (file, content) => {
  const form = new FormData();
  form.append('resources', new Blob([content], { type: 'text/xml' }), file);
  return call('POST', '/deployments', form);
};
export const createInstance = (processDefinitionId, variables) =>
  call('POST', '/process-instances', { processDefinitionId, variables });
export const activateJobs = (type, { timeout = 5000, requestTimeout = 8000, max = 5, worker = 'demo-worker' } = {}) =>
  call('POST', '/jobs/activation', { type, timeout, maxJobsToActivate: max, requestTimeout, worker });
export const completeJob = (key, variables = {}) => call('POST', `/jobs/${key}/completion`, { variables });
export const failJob = (key, { retries, retryBackOff = 0, errorMessage }) =>
  call('POST', `/jobs/${key}/failure`, { retries, retryBackOff, errorMessage });
export const throwJobError = (key, errorCode, errorMessage, variables = {}) =>
  call('POST', `/jobs/${key}/error`, { errorCode, errorMessage, variables });
export const searchInstances = (filter) => call('POST', '/process-instances/search', { filter });
export const searchUserTasks = (filter) => call('POST', '/user-tasks/search', { filter });
export const completeUserTask = (key, variables) => call('POST', `/user-tasks/${key}/completion`, { variables });
export const searchIncidents = (filter) => call('POST', '/incidents/search', { filter });

// Long-poll worker loop. At-least-once: if a handler doesn't complete before `timeout`, the job is re-delivered.
export function startWorker(type, handler, opts = {}) {
  let running = true;
  (async () => {
    while (running) {
      try {
        const { jobs } = await activateJobs(type, opts);
        await Promise.all(jobs.map(async (job) => {
          try {
            const out = await handler(job);
            if (out === NO_ACK) return;               // simulate worker crash before acking
            if (out?.bpmnError) await throwJobError(job.jobKey, out.bpmnError.code, out.bpmnError.message, out.variables);
            else await completeJob(job.jobKey, out ?? {});
          } catch (err) {
            await failJob(job.jobKey, { retries: Math.max(job.retries - 1, 0), retryBackOff: 1500, errorMessage: String(err.message) });
          }
        }));
      } catch (err) {
        console.error(`[worker:${type}]`, err.message);
        await new Promise((r) => setTimeout(r, 1000));
      }
    }
  })();
  return () => { running = false; };
}
export const NO_ACK = Symbol('no-ack');
