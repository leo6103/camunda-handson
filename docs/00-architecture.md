# Camunda 8 architecture (from first principles)

## 1. In one sentence
Zeebe is a **replicated distributed log** that records every change to a process instance; the engine is a state machine that reads that log. Your worker does not live inside the engine: it **pulls jobs**, runs code, and reports the result.

## 2. Components
| Component | Role | Notes |
|---|---|---|
| Broker (Zeebe) | Runs the engine, keeps state in RocksDB, writes the log | Each partition = 1 log + 1 state |
| Partition + Raft | Each partition has 1 leader + followers; commits when a majority acknowledges | `replicationFactor` 3, `partitionCount` N to scale writes |
| Gateway | gRPC/REST entry point, routes to the partition leader | Stateless, scales horizontally |
| Exporter | Pushes records out (ES/OpenSearch/RDBMS) | Produces the data for Operate/Tasklist/Optimize |
| Secondary storage | Read store for UI/search (ES, OpenSearch, RDBMS) | Eventually consistent with the log |
| Operate / Tasklist | Monitor instances, handle incidents / user tasks | Reads from secondary storage |
| Connectors runtime | Runs prebuilt outbound/inbound connectors (REST, Slack, AI Agent...) | Essentially a prebuilt job worker |
| Identity | Auth, roles, tenants | Disabled in the local demo |

## 3. Lifecycle of a service task (be able to explain it without notes)
1. Instance reaches the service task -> engine writes `JOB CREATED` to the log.
2. Worker calls `ActivateJobs(type)` (long poll) -> job is locked for `timeout`.
3. Worker runs its logic; calls `Complete`, or `Fail(retries-1, backoff)`, or `ThrowError(code)`.
4. No response within `timeout` -> job is handed out again (**at-least-once**).
5. `retries = 0` -> **incident**: the instance stops but is not lost; fix the cause, then retry in Operate.
=> Consequence: handlers must be **idempotent** (idempotency key = business key + step), and external side effects must be written to a ledger before replying.

## 4. Architecture points worth digging into
- **The log is the truth, the UI is a shadow**: Operate lags the engine by a few hundred ms; tests must not assert through Operate.
- **Event-sourced state**: snapshot + replay; if a broker dies, a follower becomes leader from the log.
- **Backpressure**: the broker rejects requests when overloaded (RESOURCE_EXHAUSTED); clients must retry with jitter.
- **Variable scope & size**: variables live in state, large -> slow; store references instead of payloads.
- **Message correlation**: `correlationKey` + TTL; a message that arrives before the instance still matches while the TTL lasts; dedup with `messageId`.
- **Timer / boundary event**: stored in state, survive restarts; used for SLAs, timeouts, escalation.
- **Compensation vs rollback**: there are no cross-service transactions; use a saga + compensation handlers.
- **Multi-tenancy, versioning**: old instances keep running on the BPMN version they started with; instance migration is a separate operation.
- **Process vs business DB**: Camunda holds the flow state, not the business data (see `ledger` in project 01).

## 5. Project -> component map
| Project | Touches |
|---|---|
| 01 order-fulfilment | job protocol, retry, error event, incident, user task |
| 02 order-to-cash-saga | saga, DMN, message correlation, timer, call activity |
| 03 long-running-provisioning | long-running, event sub-process (cancel), backoff, cleanup |
| 04 agentic-support | ad-hoc sub-process, AI agent, guardrail, HITL |
| 05 ops-observability | exporter, metrics, partition/backpressure, load test, RCA |
