// Deploy the BPMN in this repo to whichever cluster CAMUNDA_REST_URL points at.
// The repo is the source of truth: Web Modeler is where the diagram is drawn, this is what ships.
import { readFileSync } from 'node:fs';
import { basename } from 'node:path';
import { validateConfig, config } from './config.js';
import { deploy } from './camunda.js';
import { log } from './log.js';

validateConfig();
const file = process.argv[2] ?? new URL('../bpmn/ecommerce-order-process.bpmn', import.meta.url).pathname;
const xml = readFileSync(file, 'utf8');

const res = await deploy(basename(file), xml);
for (const d of res?.deployments ?? []) {
  const p = d.processDefinition ?? d;
  log.info('deployed', { processDefinitionId: p.processDefinitionId, version: p.processDefinitionVersion, key: p.processDefinitionKey });
}
log.info(`deployed ${basename(file)} to ${config.restUrl}`);
