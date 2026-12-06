# Brainstorm: architecture & trade-offs

Living notes: add my own answers after each project.

## Design questions
1. Should logic live in BPMN, DMN, or the worker? (rule: flow/waiting/retry -> BPMN; rules that change with the business -> DMN; computation/IO -> worker)
2. One big process or many small processes linked by call activity / message? Boundary = team ownership + different lifecycles.
3. Orchestration (Camunda coordinates) vs choreography (event bus)? When you need end-to-end state visibility, SLAs, human steps -> orchestration.
4. Worker polling vs push? Why did Zeebe choose pull (backpressure on the worker side, no service discovery needed)?
5. Is exactly-once real? No; at-least-once + idempotency. How to do it for each kind of side effect (payment, email, K8s API).
6. When to use an AI agent inside a process? Steps that are hard to express as rules, where the result can be verified/approved; always wrap it: tool allow-list, step budget, human approval.
7. Scale: where is the first bottleneck (partition writes, exporter, secondary storage, worker)? Measure before guessing.
8. Self-managed vs SaaS: cost of operating broker/ES vs usage-based pricing.

## Operational questions (short answers)
- What happens if the worker dies midway after it has already charged the card?
- An instance is stuck in an incident: how do you handle it, what is the process?
- Difference between a message start event, a message catch event, and a signal?
- How do you change a BPMN while instances are still running?
- Why does Operate lag behind even though the job is already complete?
- Design a refund saga for when the accounting step fails after the goods have shipped?

## Risks / limits to state plainly
- The stack runs on one VPS with one broker partition: it proves behaviour and integration, not scale.
- Extraction quality is measured on a small invented corpus (processes/invoice-intake), not on real supplier documents.
