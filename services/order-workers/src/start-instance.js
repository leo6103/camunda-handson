// Start one process instance.
//   node src/start-instance.js                       happy path
//   node src/start-instance.js --in-stock false      out-of-stock branch
//   node src/start-instance.js --no-amount           malformed order -> incident at Validate order
//   node src/start-instance.js --simulate-lost-ack   worker dies after charging -> redelivery
import { validateConfig, config } from './config.js';
import { createInstance } from './camunda.js';
import { log } from './log.js';

validateConfig();

const argv = process.argv.slice(2);
const flag = (name) => argv.includes(`--${name}`);
const opt = (name, fallback) => {
  const i = argv.indexOf(`--${name}`);
  return i >= 0 && argv[i + 1] && !argv[i + 1].startsWith('--') ? argv[i + 1] : fallback;
};

const orderId = opt('order-id', `ORD-${Date.now().toString(36).toUpperCase()}`);
const variables = {
  orderId,
  customerId: opt('customer-id', 'CUST-001'),
  items: [{ sku: opt('sku', 'SKU-1'), quantity: Number(opt('quantity', 1)) }],
};
if (!flag('no-amount')) variables.amount = Number(opt('amount', 120));
const inStock = opt('in-stock', null);
if (inStock !== null) variables.inStock = inStock === 'true';
if (flag('simulate-lost-ack')) variables.simulateLostAck = true;

const res = await createInstance(config.processId, variables);
log.info('instance started', {
  processInstanceKey: res?.processInstanceKey,
  processDefinitionId: config.processId,
  orderId,
  variables,
});
