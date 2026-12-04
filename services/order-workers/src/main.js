import { config, validateConfig, describeConfig } from './config.js';
import { topology } from './camunda.js';
import { handlers } from './handlers.js';
import { invoiceHandlers } from './invoice-handlers.js';
import { WorkerFleet } from './worker-runtime.js';
import { startMetricsServer } from './metrics.js';
import { log } from './log.js';

validateConfig();
log.info(`starting ${describeConfig()}`);

// Fail loudly and early on a bad URL or bad credentials, rather than looking "up" while every poll 401s.
try {
  const t = await topology();
  log.info('connected to camunda', { brokers: t?.brokers?.length ?? 0, partitions: t?.partitionsCount, version: t?.gatewayVersion });
} catch (err) {
  log.error(`cannot reach Camunda at ${config.restUrl}: ${err.message}`);
  process.exit(1);
}

const fleet = new WorkerFleet({ ...handlers, ...invoiceHandlers });
const metrics = startMetricsServer({ isHealthy: () => fleet.healthy });
log.info(`metrics on http://${config.metricsHost}:${config.metricsPort}/metrics`);
fleet.start();

let shuttingDown = false;
for (const sig of ['SIGTERM', 'SIGINT']) {
  process.on(sig, async () => {
    if (shuttingDown) return;
    shuttingDown = true;
    await fleet.stop();
    metrics.close();
    process.exit(0);
  });
}
