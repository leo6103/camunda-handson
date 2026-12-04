# ISSUE-007 Approval task raises an incident: candidateGroups expression returns a string

| | |
|---|---|
| Area | Process modelling (our model) |
| Versions | Camunda 8.10.13 |
| Severity | High while it lasted: every invoice that needed approval stopped |
| Status | Fixed; running instances recovered by migration + incident retry |

## Symptom

Every instance routed to *Approve invoice* stops with an incident:

```
Extract value error. Approve invoice
Expected result of the expression 'decision.approverGroup' to be 'ARRAY', but was 'STRING'.
```

- Before: [issue-006-007-before.mp4](media/issue-006-007-before.mp4) / [GIF with clicks](media/issue-006-007-before-reason-lost-and-candidategroups-incident.gif) (last frames: incident in Operate)
- After: [issue-006-007-after.mp4](media/issue-006-007-after.mp4) (same instance after migration, task created for `managers`)

## Reproduce

```bash
docs/issues/repro/repro.sh idp - start vandelay-corrupt-scan.pdf
# complete "Complete invoice data" in Tasklist (e.g. VI-2026-17 / 5400) -> DMN routes to managers -> incident
```

## Root cause

The DMN returns `approverGroup` as a single string (`"managers"`, `"finance"`). `zeebe:assignmentDefinition
candidateGroups="=decision.approverGroup"` must evaluate to a **list** of strings; a static
`candidateGroups="managers"` is a comma-separated string, but a FEEL expression is not converted.

## Fix (what we did)

1. Model: `candidateGroups="=[decision.approverGroup]"`.
2. Recover instances already stuck, without restarting them
   ([issue-007-migration.log](media/issue-007-migration.log)):
   - deploy the fixed model (repro: `invoice-approval-repro-idp` v2),
   - `POST /v2/process-instances/{key}/migration` with a 1:1 mapping of all element ids to the new definition,
   - `POST /v2/incidents/{incidentKey}/resolution`; the task is created again, now with `candidateGroups ['managers']`.
   The first time this happened (real process) the three stuck instances were cancelled and re-run instead.

## Proposed product fix

- Hub/Modeler: when `candidateGroups`/`candidateUsers` is a FEEL expression, hint that it must return a list (the
  linter already knows the property).
- Engine: accept a single string as a one-element list here (it already accepts the static comma form), or say
  "wrap it in [ ]" in the incident message.
