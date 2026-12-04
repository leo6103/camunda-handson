// A bounded agent: it may only call allow-listed tools, for at most MAX_STEPS steps,
// and it only ADVISES. A human user task in the BPMN makes the final decision.
// `plan` is the swappable "LLM" part. Here it is a scripted policy so the demo runs offline;
// replace it with a real model call that returns { tool, args } | { final } and nothing else changes.

const CUSTOMERS = {
  cust_trusted: { orders: 42, chargebacks: 0, last24h: 1 },
  cust_risky:   { orders: 1,  chargebacks: 2, last24h: 6 },
};
const TOOLS = {
  lookup_history: ({ customerId }) => ({ ...(CUSTOMERS[customerId] ?? { orders: 0, chargebacks: 0 }) , customerId }),
  check_velocity: ({ customerId }) => ({ ordersLast24h: CUSTOMERS[customerId]?.last24h ?? 0 }),
};
export const MAX_STEPS = 4;

function plan(order, observations) {
  if (!observations.lookup_history) return { tool: 'lookup_history', args: { customerId: order.customerId } };
  if (!observations.check_velocity) return { tool: 'check_velocity', args: { customerId: order.customerId } };
  const h = observations.lookup_history, v = observations.check_velocity;
  let score = 0.1;
  if (h.chargebacks > 0) score += 0.4 * Math.min(h.chargebacks, 2);
  if (h.orders < 3) score += 0.2;
  if (v.ordersLast24h > 3) score += 0.2;
  score = Math.min(+score.toFixed(2), 1);
  return { final: { riskScore: score, recommendation: score >= 0.6 ? 'reject' : 'approve' } };
}

export function runAgent(order) {
  const observations = {}, trace = [];
  for (let step = 1; step <= MAX_STEPS; step++) {
    const action = plan(order, observations);
    if (action.final) { trace.push({ step, final: action.final }); return { ...action.final, trace }; }
    if (!(action.tool in TOOLS)) { trace.push({ step, rejected: action.tool }); continue; } // allow-list guard
    observations[action.tool] = TOOLS[action.tool](action.args);
    trace.push({ step, tool: action.tool, args: action.args, result: observations[action.tool] });
  }
  return { riskScore: 1, recommendation: 'review', trace, note: 'step budget exhausted -> escalate to human' };
}
