# Invoice approval

A supplier invoice arrives as a PDF. The **Hub IDP template "Invoice header fields" v1** (published from
the IDP project of the same name, PDFBox + OpenAI `gpt-4.1`) extracts `invoiceNumber` and `totalAmount`,
a DMN picks the approval route, a person approves when the amount needs it, and the invoice is posted to
the ERP or the supplier is told why it was rejected.

```
Invoice received → Extract invoice header ──(complete)──→ Decide approval route → Route?
                     │  └─(fields missing)─┐                ▲                      ├─ AUTO ─────────────→ Post to ERP → posted
                     └─ Extraction failed ─┴→ Complete invoice data                ├─ APPROVAL → Approve invoice → Approved? ─ yes → Post to ERP
                                                                                   └─ REJECT ───────────→ Notify supplier → rejected  ←─ no ─┘
```

| File | What |
|---|---|
| `invoice-approval.bpmn` | Process `invoice-approval`. The extract task is the Hub template applied as-is (`zeebe:modelerTemplate` set, so Hub shows *Template: Applied*) |
| `invoice-approval-route.dmn` | Decision `invoice-approval-route`, FIRST hit: PO deviation > 2% → `REJECT`; < 1,000 → `AUTO`; 1,000–10,000 → `APPROVAL` by `managers`; ≥ 10,000 → `APPROVAL` by `finance` |
| `invoice-approval.form`, `invoice-data.form` | Tasklist forms for *Approve invoice* and *Complete invoice data* |
| `make-samples.mjs` → `samples/` | Seven fake supplier documents (all names and numbers invented), including a delivery note and a broken scan |
| `run-demo.mjs` | Deploys everything, uploads each PDF to the document store, starts one instance per sample, plays the approvers, writes `RESULTS.md` |
| `RESULTS.md` | Latest run |

Job workers for *Post to ERP* (`invoice-post-erp`) and *Notify supplier of rejection* (`invoice-notify-rejection`)
live in `services/order-workers/src/invoice-handlers.js`, idempotent per process instance. The `order-workers`
client holds `PROCESS_DEFINITION:UPDATE_PROCESS_INSTANCE` on `invoice-approval` (in
`platform/.orchestration/application.yaml`; on a running cluster it was also created once via `POST /v2/authorizations`).

## Run

```bash
set -a; . .creds/.env.platform; set +a
export CAMUNDA_CLIENT_SECRET="$ORCHESTRATION_CLIENT_SECRET"     # admin M2M client
node processes/invoice-approval/run-demo.mjs                     # deploy + run all scenarios
node processes/invoice-approval/run-demo.mjs start soylent-INV-88.pdf   # one instance; approve it yourself in Tasklist
```

Hub copy: workspace *Order Operations* → project *Invoice Approval* (uploaded; the cluster deployment above came from `run-demo.mjs`, not from Hub).

## Gotchas found while building it

- **`candidateGroups` must be a list.** `=decision.approverGroup` raises an incident at task creation
  ("Expected … 'ARRAY', but was 'STRING'"); use `=[decision.approverGroup]`.
- **Zeebe has no `errorMessageVariable`** (that is Camunda 7). The reason of a BPMN error only reaches the
  boundary event as an error *variable*: the connector's `errorExpression` is
  `bpmnError("EXTRACTION_FAILED", error.message, {extractionError: error.message})`, and the boundary
  event's output mapping lifts `extractionError` to the process so the clerk's form can show it.
- The LLM returns `totalAmount` as a number or as text (`"12,480.00"`); the template's result expression
  normalises it with `number(replace(string(x), "[^0-9.]", ""))`, and a value that is not a number becomes
  `null`, which sends the invoice to *Complete invoice data* instead of guessing.
- Hub flags `{{secrets.*}}` as legacy and suggests `camunda.secrets.*`. That form is resolved by the
  orchestration cluster's secret store, while our IDP secrets are connector environment variables, and the
  Hub-published template itself uses `{{secrets.*}}`, so it stays.
- The Cloudflare tunnel occasionally re-registers and answers 502 for a second; `run-demo.mjs` retries.

TODO: invoices are matched against `poAmount` passed in at start; a real setup would look the PO up.
TODO: the document store is in-memory, so documents of finished instances are gone after a restart.
