# ISSUE-006 The reason of a failed IDP extraction never reaches the person who fixes it

| | |
|---|---|
| Area | Process modelling with the IDP connector (our model), plus a tooling gap |
| Versions | Camunda 8.10.13, connectors 8.10.11, Hub 8.10.9 |
| Severity | Medium: the clerk sees "Extraction error, if any:" with nothing after it |
| Status | Fixed in our model; tooling improvement proposed |

## Symptom

A broken PDF makes the extraction connector fail (`Failed to extract text from PDF document: Missing root object
specification in trailer.`). The error boundary routes the invoice to *Complete invoice data*, but the form's
`{{extractionError}}` is empty and the variable is `null`.

- Before: [issue-006-007-before.mp4](media/issue-006-007-before.mp4) / [GIF with clicks](media/issue-006-007-before-reason-lost-and-candidategroups-incident.gif) (first frames: empty reason)
- After: [issue-006-007-after.mp4](media/issue-006-007-after.mp4) (form shows the PDF error)

## Reproduce

```bash
docs/issues/repro/repro.sh idp - start vandelay-corrupt-scan.pdf      # repro-idp.bpmn = broken model
```

Open the *Complete invoice data* task in Tasklist (instance used for the recording: `2251799813720687`).

## Root cause

The model used `zeebe:errorMessageVariable="extractionError"` on the error event definition. That attribute is
**Camunda 7** (`camunda:errorMessageVariable`); Zeebe has no such attribute (`git grep errorMessageVariable` in
`upstream/camunda` finds nothing) and silently ignores it. In Camunda 8 the only data that reaches an error catch
event is the **variables of the thrown error** (`BpmnEventPublicationBehavior.throwErrorEvent(…, variables)`), and
they have to be lifted to the process with an output mapping on the boundary event.

Neither the engine nor Hub's linter flagged the unknown attribute.

## Fix (what we did)

`processes/invoice-approval/invoice-approval.bpmn`, task *Extract invoice header*:

```
errorExpression = if error = null then null
                  else bpmnError("EXTRACTION_FAILED", error.message, {extractionError: error.message})
```

and on `Boundary_ExtractionFailed` the output `=extractionError → extractionError`.

## Proposed product fix

1. The IDP element template (Hub-generated) could ship a default `errorExpression` that maps connector failures to
   a BPMN error **with** `{errorCode, errorMessage}` variables, plus a ready-made "manual review" pattern, so every
   customer does not rediscover this.
2. Linting: flag unknown `zeebe:*` attributes (and Camunda 7 leftovers) on deploy or in Hub's Problems panel.
