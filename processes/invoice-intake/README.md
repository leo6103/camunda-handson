# Invoice intake (the demo)

One template, one minimal process, a varied test corpus. The point is the template-building experience in
`services/leo-idp-hub` (fields, rules, Extract, Validate, Publish); the business stays simple on purpose.

```
Document received → [Extract: Supplier invoice] → Ready? ─ yes → Data ready        ← next step goes here (RPA)
                          │                              └─ no ──→ Needs a check
                          └─ error ─────────────────────────────→ Extraction failed
```

| File | What |
|---|---|
| `template.json` | The IDP template "Supplier invoice": 5 fields with type, rules, prompt; model `gpt-4.1`, engine Fast extract, review threshold 0.5 |
| `make-samples.mjs` → `samples/`, `corpus.json` | The documents and their answer sheet (expected values, expected route, flag reasons, connector error) |
| `seed.mjs` | Builds the demo in leo-idp-hub from the two files above: project, documents, test cases, Validate, Publish to organization, process `invoice-intake` (minimal), then runs the corpus through it |
| `run.mjs` | Sends corpus documents through `invoice-intake` via the hub (all, or those matching the arguments): the flagged ones fill the Review tab, all of them show in Runs and Grafana |
| `rpa/` | The RPA step for later: `post-invoice-legacy-erp.robot` (Robot Framework, types the invoice into `services/legacy-erp`) and the RPA connector template |

```bash
set -a; . .creds/.env.platform; . .creds/.env.cf-access.camunda-agent; set +a
node processes/invoice-intake/make-samples.mjs        # only after changing the corpus
node processes/invoice-intake/seed.mjs --reset        # wipes leo-idp-hub projects + their Camunda Hub files, then seeds
```

## The template

| Field | Type | Rules | Why |
|---|---|---|---|
| `supplier` | string | | seller name |
| `invoiceNumber` | string | required, pattern `^[A-Z][A-Z0-9-]*[0-9]$` | the ERP needs it; `#7781` is flagged |
| `purchaseOrder` | string | pattern `^PO-[0-9]+$` | optional: an empty PO is fine |
| `totalAmount` | number | required | amount to pay, tax included, after discounts |
| `currency` | string | required, allowed `USD`, `EUR`, `VND` | the three currencies the legacy ERP accepts |

The names are the inputs of `rpa/post-invoice-legacy-erp.robot`, so the RPA step reads `extractedData.*` as is.

## The corpus

| Document | Tests | Route |
|---|---|---|
| acme, globex | clean invoices | ready |
| soylent | VAT 10%: total is with tax | ready |
| bluth | EUR, two pages, total on page 2 (evidence must say page 2) | ready |
| wonka | no purchase order (optional field empty) | ready |
| stark | 64,800 USD: over the legacy ERP's 50,000 limit, so the future RPA step will be refused | ready |
| minhphat | Vietnamese labels, VND written `125.400.000` | no promise (hard case) |
| initrode | 5% discount: amount due after discount | no promise (hard case) |
| tyrell | currency JPY | check: `currency` NOT_ALLOWED_VALUE |
| cyberdyne | invoice number `#7781` | check: `invoiceNumber` PATTERN_MISMATCH |
| hooli delivery note | not an invoice | check: `invoiceNumber`, `totalAmount` REQUIRED_MISSING |
| globex scan | image-only PDF | failed: NO_TEXT_LAYER (Multimodal reads it) |
| globex photo | PNG | failed: UNSUPPORTED_DOCUMENT (Multimodal reads it) |
| vandelay | 80 bytes of junk | failed: PDF_UNREADABLE |

The 11 PDFs with text are test cases (expected values saved); the three failures are plain documents. "No promise"
documents are there to look at in Validate, not to gate a build. `services/leo-idp-hub/e2e/metrics-e2e.mjs` runs
the whole corpus (plus one run with a model that does not exist, for OPENAI_ERROR) and checks every route, reason
and error against the engine and the metrics.

## Extending with the RPA step

In Camunda Hub (or Desktop Modeler) open the process, put the RPA connector task (template from
`rpa/rpa-connector-1.3.3.json`, script `post-invoice-legacy-erp` deployed as a `.rpa` resource, worker tag
`legacy-erp`) on the `yes` flow before *Data ready*, and map its inputs from `extractedData`. The worker
(`services/rpa-worker`) and the ERP (`services/legacy-erp`) already run on the VPS.
