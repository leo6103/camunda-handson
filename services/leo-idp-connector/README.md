# leo-idp-connector

Our own outbound connector, job type **`leo:idp-extract:1`**, in a standalone Camunda connector runtime
(Spring Boot 4.2 + the official Connector SDK 8.10, Apache 2.0). It replaces Camunda's
`io.camunda:idp-unstructured-connector-template:1` for templates published from `services/leo-idp-hub`.

## What it adds over Camunda's IDP connector

| | Camunda's connector | leo:idp-extract |
|---|---|---|
| Answer | `extractedFields` only | `extractedFields` (same shape) **plus `fieldDetails`** per field |
| Where is the value | not returned | `page` and a verbatim `quote` |
| Is the evidence real | not checked | `grounded`: the quote is looked up in the page text (case, accents, punctuation and Vietnamese đ folded); a quote on another page corrects `page`; `false` means the model invented it |
| How sure was the model | not returned | `confidence` = lowest token probability inside the value, `averageProbability` = geometric mean (OpenAI `logprobs`) |
| Field types | free text | the connector tells the model each field's type; the hub's template coerces the answer |
| Failures | one generic BPMN error in Hub | error codes: `PDF_UNREADABLE`, `NO_TEXT_LAYER`, `UNSUPPORTED_DOCUMENT`, `OPENAI_ERROR` (API's own message, never the key), `OPENAI_UNREACHABLE`, `MODEL_ANSWER_INVALID`, `HEADERS_INVALID` |

Engines: `pdfBox` (the model gets the text of every page with `=== PAGE n ===` markers) and `multimodal` (the model gets
the PDF/image itself; quotes are still checked when the PDF has a text layer, not on scans).

## Inputs and output

Inputs (what the generated template sets): `document` (Camunda document), `extractor` (`pdfBox`|`multimodal`), `model`,
`endpoint`, `headers` (JSON; both are `{{secrets.IDP_OPENAI_COMPATIBLE_*}}`, the same secrets Hub's IDP uses), `fields`
(`[{name, type, prompt, required}]`).

```json
{
  "extractedFields": { "invoiceNumber": "INV-2026-0412", "totalAmount": 12480 },
  "fieldDetails": { "invoiceNumber": { "value": "INV-2026-0412", "page": 1, "quote": "Invoice No.: INV-2026-0412",
                    "grounded": true, "confidence": 1.0, "averageProbability": 1.0 } },
  "metadata": { "tokenUsage": 594, "latencyMs": 1210, "model": "gpt-4.1", "extractor": "pdfBox", "pages": 1, "textTruncated": false }
}
```

## Metrics (`/actuator/prometheus`, scraped by Prometheus inside Docker)

| Prometheus name | Labels | Meaning |
|---|---|---|
| `leo_idp_extractions_total` | `outcome` success/failed, `error` (connector error code, `none`), `attempt` first/retry | one per job execution |
| `leo_idp_tokens_total` | `kind` input/output | OpenAI usage (`prompt_tokens` / `completion_tokens`) |
| `leo_idp_cost_usd_total` | | tokens at list price |
| `leo_idp_extraction_duration_seconds` | `outcome` | time of one extraction, model call included |

Every series also has `template_id`, `template_version` (from the task headers `leoTemplateId` / `leoTemplateVersion`
that templates published by leo-idp-hub carry; `draft` for the hub's own test runs), `source` (`runtime` = a process
built from a template, `design` = the hub's test process `leo-idp-extract-test`) and `model`. No label per document or
instance. `attempt=retry` means the same element instance was seen before (a retried job), so documents are not counted
twice. Prices: env `LEO_IDP_PRICES` = `model=input/output,...` in USD per 1M tokens; the default is OpenAI's list price
for gpt-4.1, gpt-4.1-mini, gpt-4o and gpt-4o-mini (TODO: re-check against the pricing page). `metadata` in the output now
also has `inputTokens`, `outputTokens` and `costUsd`.

Generated templates also put the error code into the process: `extractionErrorCode` next to `extractionError`.

STP is not counted here: the generated process decides it (gateway after the extraction), so leo-idp-hub reads it from
the engine. Dashboard and verification: `platform/README.md` (Monitoring).

## Honest limits
- `confidence` is the model's token probability, **not a calibrated accuracy**. It ranks values (a value at 0.62 is
  worth a look, one at 1.0 usually is fine); it can still be confidently wrong, which is why `grounded` exists, and even
  a real quote can belong to a different value. Tune the threshold on your own test set.
- OpenAI-compatible endpoints must support `logprobs` and `response_format: json_object`; without logprobs the
  confidence is `null` and nothing is flagged for low confidence.
- Text is capped at 150k characters per call (`textTruncated`).

## Build, test, run
```bash
docker run --rm -v "$PWD":/src -v leo-m2:/root/.m2 -w /src maven:3.9-eclipse-temurin-21 mvn -B test   # 26 tests, fake OpenAI server
scripts/redeploy.sh leo-idp-connector        # rebuild + restart on the VPS (tests run in the image build)
```
Runtime config in `src/main/resources/application.yml`; Keycloak client `leo-idp-connector` (role `connectors`), secrets
from `.env.connectors` (same file as the platform's connectors) and `.env.leoconnector`. About 430 MB RAM measured after a few runs (heap capped at 320 MB).

Why a separate runtime and not a jar in the `connectors-bundle` image: the bundle is a Spring Boot fat jar with its own
classloader, a jar dropped next to it shares a flat classpath with Jackson and the SDK, and restarting it would interrupt
Hub's IDP. A separate container isolates both.

## Found while building it
- The connectors 8.10 starter is on **Spring Boot 4**; a 3.5 parent compiles but fails at start-up (`conventionErrorViewResolver` defined twice).
- Spring Boot 4 auto-configures Jackson 3 while the SDK still speaks Jackson 2, so the function creates its own `ObjectMapper`.
- Vietnamese `đ` does not decompose under Unicode NFKD, so "đơn" never matched "don" until it was mapped by hand (test `GroundingTest`).
