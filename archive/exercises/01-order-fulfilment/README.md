# Camunda 8 order-fulfilment demo

Small, runnable demo of the ideas Camunda sells: durable orchestration, at-least-once delivery with idempotent workers,
compensation, human-in-the-loop, and a **bounded agent** inside a deterministic process.

```bash
npm run up (from repo root)  # Camunda 8.10 single node (Zeebe + Operate + Tasklist), H2, no Elasticsearch
node src/run-demo.js          # deploys bpmn/order.bpmn, starts workers, runs 5 scenarios (Node 22, zero deps)
```
UI: http://localhost:8080/operate (demo / demo). Local API is unauthenticated: dev only.

## What each scenario shows
| | Scenario | Concept |
|---|---|---|
| A | flaky inventory + worker dies after charging | `failJob` retry; job redelivered; **idempotency key** prevents double charge |
| B | card declined | worker throws BPMN error `PAYMENT_DECLINED` -> boundary event -> **compensation** (release stock) |
| C/D | amount >= 1000 | agent gathers evidence with allow-listed tools (max 4 steps), **human user task** decides |
| E | `amount` missing | FEEL expression fails -> **incident** (instance parked, not lost); debug in Operate |

## Layout
- `bpmn/order.bpmn`: the flow (open in Camunda Modeler or Operate). Flow = control; workers = business logic; ledger = business DB.
- `src/zeebe.js`: ~60-line REST client (`/v2/deployments`, `/jobs/activation`, `/jobs/{key}/completion|failure|error`, search).
- `src/workers.js`: idempotent handlers. `src/ledger.js`: file-based stand-in for the business database.
- `src/agent.js`: bounded agent. The planner is a **scripted policy so the demo runs offline** (no API key); swap `plan()` for an LLM call returning `{tool,args}` or `{final}`; the allow-list, step budget and human approval stay as they are.

## Honest limits
- Not production: single node, no auth, file ledger, scripted "LLM". The point is the failure semantics, not scale.
- Uses a user task for approval, not the Camunda AI Agent connector / ad-hoc sub-process (that needs an LLM key and the connectors runtime).
