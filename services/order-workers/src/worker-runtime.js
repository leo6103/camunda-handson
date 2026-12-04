// One long-poll loop per job type, plus the bookkeeping a deployed worker needs:
// jittered backoff when the broker is unreachable, metrics, and a graceful SIGTERM that stops
// polling but lets in-flight jobs finish before the process exits.
import { activateJobs, completeJob, failJob, throwJobError, CamundaError } from './camunda.js';
import { config } from './config.js';
import { inc, addGauge } from './metrics.js';
import { log } from './log.js';

/** Return this from a handler to deliberately NOT answer the broker (simulates a worker crash). */
export const NO_ACK = Symbol('no-ack');
/** Return `bpmnError(code, message)` to raise a catchable BPMN error instead of completing. */
export const bpmnError = (code, message, variables = {}) => ({ __bpmnError: { code, message, variables } });
/** Return `fatal(message)` to burn all retries at once and park the instance as an incident. */
export const fatal = (message) => ({ __fatal: message });

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export class WorkerFleet {
  #controller = new AbortController();
  #inFlight = 0;
  #stopping = false;
  #loops = [];
  #consecutivePollErrors = 0;

  constructor(handlers) { this.handlers = handlers; }

  get healthy() { return !this.#stopping && this.#consecutivePollErrors < 5; }

  start() {
    for (const [type, handler] of Object.entries(this.handlers)) this.#loops.push(this.#loop(type, handler));
    log.info(`polling ${Object.keys(this.handlers).length} job types: ${Object.keys(this.handlers).join(', ')}`);
  }

  async #loop(type, handler) {
    while (!this.#stopping) {
      let jobs = [];
      try {
        ({ jobs = [] } = (await activateJobs(type, { signal: this.#controller.signal })) ?? {});
        this.#consecutivePollErrors = 0;
      } catch (err) {
        if (this.#stopping || err.name === 'AbortError') break;
        this.#consecutivePollErrors++;
        inc('camunda_poll_errors_total', { type });
        const wait = Math.min(30_000, 500 * 2 ** Math.min(this.#consecutivePollErrors, 6)) * (0.5 + Math.random());
        const cause = err.cause?.code ?? err.cause?.message ?? '';
        log.error(`poll ${type} failed (${this.#consecutivePollErrors}x): ${err.message}${cause ? ` (${cause})` : ''} — retrying in ${Math.round(wait)}ms`);
        // Stale keep-alive sockets can outlive a recreated orchestration container and never recover.
        // After this many failures in a row, exit and let the container restart policy start us clean.
        if (this.#consecutivePollErrors >= Number(process.env.WORKER_EXIT_AFTER_POLL_ERRORS ?? 20)) {
          log.error('too many consecutive poll errors, exiting so the container restarts');
          process.exit(1);
        }
        await sleep(wait);
        continue;
      }
      if (jobs.length) inc('camunda_jobs_activated_total', { type }, jobs.length);
      // Handle the batch in parallel; the next poll waits for it so we never exceed maxJobs in flight.
      await Promise.all(jobs.map((job) => this.#handle(type, handler, job)));
    }
  }

  async #handle(type, handler, job) {
    this.#inFlight++;
    addGauge('camunda_jobs_in_flight', {}, 1);
    const jobKey = job.jobKey ?? job.key;
    try {
      const out = await handler(job);

      if (out === NO_ACK) {
        log.warn(`${type} ${jobKey}: not acknowledging on purpose — the lease will expire and the job comes back`);
        return;
      }
      if (out?.__bpmnError) {
        const { code, message, variables } = out.__bpmnError;
        await throwJobError(jobKey, code, message, variables);
        inc('camunda_jobs_bpmn_error_total', { type });
        return;
      }
      if (out?.__fatal) {
        // retries: 0 parks the instance as an incident instead of looping on an error that will never pass.
        await failJob(jobKey, { retries: 0, errorMessage: out.__fatal });
        inc('camunda_jobs_failed_total', { type });
        log.warn(`${type} ${jobKey}: ${out.__fatal} — raised an incident`);
        return;
      }
      await completeJob(jobKey, out ?? {});
      inc('camunda_jobs_completed_total', { type });
    } catch (err) {
      inc('camunda_jobs_failed_total', { type });
      const retries = Math.max((job.retries ?? 1) - 1, 0);
      log.error(`${type} ${jobKey}: ${err.message} — failing with ${retries} retries left`);
      try {
        await failJob(jobKey, { retries, retryBackOff: 2000, errorMessage: String(err.message).slice(0, 500) });
      } catch (failErr) {
        // Nothing more we can do: the lease will expire and the broker hands the job out again.
        if (!(failErr instanceof CamundaError && failErr.status === 404)) log.error(`could not report failure for ${jobKey}: ${failErr.message}`);
      }
    } finally {
      this.#inFlight--;
      addGauge('camunda_jobs_in_flight', {}, -1);
    }
  }

  async stop() {
    if (this.#stopping) return;
    this.#stopping = true;
    log.info('shutting down: stopping polls, waiting for in-flight jobs');
    this.#controller.abort();
    const deadline = Date.now() + config.shutdownGraceMs;
    while (this.#inFlight > 0 && Date.now() < deadline) await sleep(200);
    if (this.#inFlight > 0) log.warn(`${this.#inFlight} job(s) still running at the deadline — their leases will expire and Camunda will redeliver`);
    await Promise.allSettled(this.#loops);
    log.info('stopped');
  }
}
