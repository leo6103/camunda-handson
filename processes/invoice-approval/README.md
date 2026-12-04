# Invoice approval

A supplier invoice arrives as a PDF. The **Hub IDP template "Invoice header fields" v1** (published from
the IDP project of the same name, PDFBox + OpenAI `gpt-4.1`) extracts `invoiceNumber` and `totalAmount`,
a DMN picks the approval route, a person approves when the amount needs it, and the invoice is posted to
the ERP or the supplier is told why it was rejected. The ERP is a legacy web app with no API, so posting is
done by an **RPA bot** (Camunda RPA worker + Robot Framework) that types the invoice into its screens.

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
| `make-samples.mjs` → `samples/` | Eight fake supplier documents (all names and numbers invented), including a delivery note and a broken scan |
| `run-demo.mjs` | Deploys everything, uploads each PDF to the document store, starts one instance per sample, plays the approvers, writes `RESULTS.md` |
| `RESULTS.md` | Latest run |

## The RPA step

`Post invoice in legacy ERP (RPA)` uses the official RPA connector template (`rpa-connector-1.3.3.json`,
`camunda.connectors.rpa`; Hub self-managed does not ship it, so it is published to the workspace from this file).

| Piece | Where |
|---|---|
| Script | `post-invoice-legacy-erp.robot` (Robot Framework). `run-demo.mjs deploy` wraps it into `post-invoice-legacy-erp.rpa` (JSON: `id`, `name`, `executionPlatform*`, `script`) and deploys it like a BPMN |
| Link from BPMN | `zeebe:linkedResource linkName="RPAScript" resourceId="post-invoice-legacy-erp" resourceType="RPA" bindingType="latest"` |
| Job type | `camunda::RPA-Task::legacy-erp` (template FEEL: prefix + worker label `legacy-erp`) |
| Worker | `services/rpa-worker` on the VPS, worker tag `legacy-erp`, one job at a time |
| Target | `services/legacy-erp` (ACME Finance 2003): login, screen AP-102, refuses duplicates (E-042) and amounts over 50,000 (E-051) |

What the script does: sign on, open *Post new invoice*, type supplier / invoice no. / PO / amount / currency, press
Post, screenshot the result and upload it as a Camunda document (`erpScreenshot`), then either return
`erpDocumentId` or throw BPMN error `ERP_REJECTED` with the ERP's message. The boundary event sends that to
*Handle ERP refusal* (accounts payable), and the instance ends *Invoice parked*.

Reset the legacy ERP before a clean demo run (otherwise every invoice is a duplicate):

```bash
ssh leo-hetzner-vps-01 'docker exec legacy-erp rm -f /app/state/erp.json && docker restart legacy-erp'
```

The old Node handler `invoice-post-erp` in `services/order-workers` is no longer used by this process.

Job worker for *Notify supplier of rejection* (`invoice-notify-rejection`)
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

Each one has a write-up with repro, logs and before/after recordings in [docs/issues](../../docs/issues/README.md).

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
- **RPA worker needs `CAMUNDA_CLIENT_ENABLED=true`**, otherwise it starts, logs "Zeebe check skipped as client is not
  enabled" and never takes a job. The client also needs the cluster's `rpa` role (+ `DOCUMENT:CREATE` to upload).
- **The upstream RPA image has no browser.** `services/rpa-worker` adds Google Chrome; Selenium Manager fetches the
  driver. Chrome runs headless with `--no-sandbox` inside the container.
- ~~A BPMN error drops RPA output variables~~: wrong, disproved by a repro ([ISSUE-003](../../docs/issues/ISSUE-003-bpmn-error-drops-rpa-outputs-NOT-A-BUG.md)). The script still passes the screenshot inside the error variables, which is harmless.
- **Operate ignored the RPA screenshot** as a document: the RPA library writes `metadata.processInstanceKey` as a
  number, Operate's schema (`camunda-api-zod-schemas`) wants a string. The script stringifies it.
- **Hub shows "Template: Not found"** for an RPA task until the RPA connector template is published to the
  workspace, and the BPMN must carry `zeebe:modelerTemplateVersion` matching the published version.
- The worker's secrets backend is the SaaS one; on self-managed the ERP credentials reach the script as environment
  variables (`%{LEGACY_ERP_PASSWORD}`).
- The Cloudflare tunnel occasionally re-registers and answers 502 for a second; `run-demo.mjs` retries.

TODO: invoices are matched against `poAmount` passed in at start; a real setup would look the PO up.
TODO: the document store is in-memory, so documents of finished instances are gone after a restart.
