# leo-idp-hub

A self-built IDP hub (PoC) on top of Camunda 8.10, to prove that a hub we run ourselves can **save an extraction
template and use it in a new process**. Spring Boot 3.5 (Java 21) + React 19 with Carbon (the design system of Camunda
Hub), login through the same Keycloak realm as Hub/Operate.

## What it does (OpenAI features only)

The screens copy Camunda Hub's IDP project layout (checked side by side against Hub 8.10): the pill tabs *Upload
documents / Extract data / Validate extraction*, with *Versions*, *Publish* and a menu (*Settings*) on the right; Extract
data has the Extraction fields card above Model & extraction and the document on the right. What Hub does not have is
added as two more tabs (*Review*, *Runs*) or inside a tab (field rules under "Type, required and rules", evidence under a
value, *Compare models* under Validate), never as a new layout.

| Hub screen | leo-idp-hub |
|---|---|
| IDP projects | create with model (gpt-4.1, gpt-4.1-mini, gpt-4o, gpt-4o-mini) and engine (Fast extract = PDFBox text, Multimodal) |
| Upload documents | PDF / images, stored in the hub's Postgres |
| Extract data | fields = name + **type** (string, number, date, boolean) + prompt + required (string fields also take **allowed values** and a **pattern**); *Extract document* runs the cluster's IDP connector; expected values; *Save as test case* |
| Validate extraction | re-runs all test cases, per-field pass/fail and accuracy; *Compare models* runs them with two to four models side by side (accuracy per field, tokens, latency) |
| *(not in Hub)* Review | the queue of extractions with a flagged value; a person fixes the values next to the document and *Save as test case* turns them into the document's expected values |
| *(not in Hub)* Evidence and review | every value shows its page, the quote and whether the quote is really in the document, plus how sure the model was; each field gets a **verdict** (see below) and processes built from the template route a document with any flagged field to "Review extraction" |
| Versions / Publish | versioned element template (JSON); each version is **published into Camunda Hub automatically** (see below), or download it for Desktop Modeler |
| *(not in Hub)* Create process | generates a BPMN from a published version, deploys it, starts it with a document, follows the instance |
| *(not in Hub)* Runs | every extraction with tokens and latency |

## How it fits together

```
Browser (React) --PKCE login--> Keycloak (realm camunda-platform, public client leo-idp-hub)
   |  Bearer token
   v
Spring Boot API (resource server, validates iss + azp)  --JPA--> leo-idp-hub-db (Postgres)
   |  client credentials (client leo-idp-hub-backend, never the user's token)
   v
Camunda REST v2: POST /documents, /deployments, /process-instances (awaitCompletion), searches
   v
Zeebe -> job leo:idp-extract:1 -> leo-idp-connector (services/leo-idp-connector) -> OpenAI
        (secrets {{secrets.IDP_OPENAI_COMPATIBLE_*}}: the hub holds no LLM key)
```

Since version 0.2 templates target **our own connector** (`leo:idp-extract:1`, see `services/leo-idp-connector`), not
Camunda's. Versions published before that (job type `io.camunda:idp-unstructured-connector-template:1`) still download
as templates but cannot build a process: publish a new version.

Design choices that differ from Camunda Hub:
- **No job worker in the hub.** Test extraction starts an instance with `awaitCompletion` and reads the variables
  from the response, so there is nothing to expire (Hub's worker holds a user token: docs/issues/ISSUE-001).
- **Typed fields.** The type adds a hint to the prompt and the template's result expression coerces the answer
  (number, ISO date, boolean) and lists missing required fields in `extractionMissingFields`. The same rules exist in
  Java for design-time results; `TemplateFeelTest` runs the real FEEL engine on both.
- **Templates in the hub's own DB**, versioned; the process generator rebuilds the field list from the published
  template, so later edits to the project never change a deployed process.

## The verdict of a field (validation status)

Production has no expected value to compare with, so each value is judged by what the extraction itself tells us.
`normalized.validation` in a run holds, per field, a `status` and the `reasons`:

| status | meaning |
|---|---|
| `OK` | there is a value and it passed every check |
| `EMPTY` | no value and none was required: nothing to look at |
| `REVIEW` | a person should look; `reasons` lists every cause |

| reason | when |
|---|---|
| `REQUIRED_MISSING` | required field with no value (a value that does not fit its type counts as no value) |
| `LOW_CONFIDENCE` | lowest token probability inside the value is below the project's review threshold |
| `QUOTE_NOT_FOUND` | the quote the model gave is not in the document (it made up its evidence) |
| `PATTERN_MISMATCH` | the value does not contain a match of the field's regular expression |
| `NOT_ALLOWED_VALUE` | the value is not in the field's allowed values (compared ignoring case) |

`needsReview` is true when any field is `REVIEW`. The same rule runs in the published template's FEEL, which returns the
names in `extractionMissingFields`, `extractionLowConfidenceFields` and `extractionInvalidFields`; the generated process
goes to "Review extraction" unless all three are empty. `TemplateFeelTest` runs the real FEEL engine on both sides.

Rules (allowed values, pattern) are for string fields only: number, date and boolean are already limited by their type.
A value that breaks a rule is **kept** (so the reviewer sees what the model said), unlike a value that does not fit its type,
which becomes null. The connector also tells the model the rules in the prompt (`leo-idp-connector` >= this version;
fields without rules produce the same JSON as before, so an older connector keeps working until rules are used).

## Generated processes
*Create process from template* offers two shapes. **Minimal** (default): extract, then *Data ready* when nothing is
flagged, *Needs a check* otherwise, *Extraction failed* on a connector error; the place to add the next step (an RPA
posting) is the `yes` flow before *Data ready*, reading `extractedData.*`. **With review**: flagged and failed documents
go to a *Review extraction* user task (group `reviewers`). STP counts *Data ready* against the rest in both.
The demo built this way: `processes/invoice-intake`.

## Review, test cases and model comparison

- **Review queue** (`GET /api/projects/{id}/review`): the latest extraction per document that a person made in the hub
  (runs of kind `EXTRACT` or `PROCESS`; test-case and comparison runs never enter) not reviewed yet, if it
  finished with a flagged field or failed. A failed one shows its connector error code (`error_code`, V8) with what
  to do: a damaged file (`PDF_UNREADABLE`) cannot be shown at all, a scan or an image is shown and read by eye, a model
  error leaves the document fine; the reviewer types every value.
  `POST /api/runs/{id}/review {values, saveAsTestCase}` stores what the reviewer settled on with the run (`corrections`)
  and, with `saveAsTestCase`, writes them as the document's expected values. Blank means "no value in the document".
- **Model comparison** (`POST /api/projects/{id}/compare {models}`): runs every test case once per model (a model listed
  twice runs once) and returns one validation per model with per-field scores, tokens and average latency. Runs are kept
  with `kind = COMPARE`. Costs are not shown: the connector reports total tokens, not input and output separately.
- **Instances of generated processes** join the queue too. Starting one from the hub (`POST /api/processes/{id}/instances`)
  keeps the uploaded document (`source = PROCESS`, hidden from the sample documents) and a run of kind `PROCESS` that is
  `RUNNING`. Each time the queue is read, running ones are looked up in the cluster: when the process has its
  `extractedData` the run gets the same verdicts as a hub extraction, and an instance that ended without a result is
  marked failed. Reviewing such a run also completes the instance's open "Review extraction" user task with the
  reviewed values (`reviewedData`, `reviewedBy`, local to the task: the generated BPMN does not map them out, so a task completed by hand in Tasklist still works); if that fails it is logged and the review is still stored.
  Instances started by other systems (not through the hub) are not known to the hub and stay in Tasklist only.
- **Saved results**: the last validation and the last comparison of a project are stored (`idp_validation`) and read
  back with `GET /api/projects/{id}/validation`, so the Validate screen is the same after a reload. Only the latest of
  each is kept; the individual runs stay in Runs.

## Publishing into Camunda Hub (automatic)
*Publish* is a menu like Hub's: **Publish to workspace** creates a Hub version of the file that is not shared
(`organizationPublic: false`, stored as `hub_scope = WORKSPACE`), **Publish to organization** shares it (shared
resources, listed in "Choose element template" for everyone). `POST /api/projects/{id}/versions {scope}`; without a
scope it is ORGANIZATION, as before. Hub's public API has only that one flag, so "workspace" here means the version
lives in the Hub project below and is not shared further.

Publishing a version here also creates/updates the element-template file `<project>.json` in the Hub project **Leo IDP Hub**
(created on first use, in the first workspace) and creates a Hub *version* shared organization-wide, which is what lists
a template in Hub's "Choose element template". Nobody downloads, uploads or clicks Publish in Hub. If Hub is down the
local publish still succeeds; the version shows a red **failed** tag and a Retry button (`POST /api/versions/{id}/hub`).

How it is wired (Hub 8.10 public API v2, `/api/v2/{workspaces,projects,files,versions}`):
- Hub's API accepts a token only if its audience is `web-modeler-public-api` **and** Identity grants the caller
  `create/read/update/delete:*` on that API (Hub asks Identity for these per token; a Keycloak audience mapper alone gives
  200 on `/info` with every permission `false`, and 403 on the v2 API).
- So `platform/.identity/application.yaml` declares an M2M application `leo-idp-hub-sync` with those permissions
  (component preset `webmodeler`, same mechanism as Connectors). Identity creates the Keycloak client at startup but
  may ignore the preset's secret, so `scripts/keycloak-clients.sh` pins it to `HUB_SYNC_CLIENT_SECRET`.
- The hub backend gets that secret as `CAMUNDA_HUB_CLIENT_SECRET` (`.env.leohub`, written by `scripts/deploy.sh`);
  without it the sync is off and everything else works as before. Other settings: `CAMUNDA_HUB_API_URL`
  (default `http://hub:8081/api/v2`), `CAMUNDA_HUB_WORKSPACE` (key or name), `CAMUNDA_HUB_PROJECT`, `CAMUNDA_HUB_AUTO_SYNC`.
- Our project <-> Hub file mapping lives in `idp_project.hub_file_key`; if the file is deleted in Hub it is created again.

## Proof that it works

Screens of the seeded demo (`processes/invoice-intake/seed.mjs`): [upload documents](../../docs/leo-idp-hub/media/documents.jpg)
(the corpus, test cases marked), [extract data](../../docs/leo-idp-hub/media/extract.jpg) (value, verdict, certainty,
page and quote per field), [validate extraction](../../docs/leo-idp-hub/media/validate.jpg) (55/55 fields over 11 test
documents), [versions](../../docs/leo-idp-hub/media/versions.jpg) (published to the organization, in Camunda Hub, the
minimal process built from it).
Generated artifacts (the published template and the minimal process) in [docs/leo-idp-hub/artifacts](../../docs/leo-idp-hub/artifacts).

| Level | What | Result |
|---|---|---|
| Unit | 20 FEEL cases (generated result expression, incl. the review rule, evaluated by the real FEEL engine vs the Java normaliser), template and BPMN structure, snapshot of a published version, value matching | pass |
| Integration | whole design loop over HTTP with H2, JWT, a stubbed cluster, legacy-version rejection (30 tests with the above, run in the Docker build) | pass |
| Connector | 26 tests with a fake OpenAI server (`services/leo-idp-connector`) | pass |
| End to end | `e2e/e2e.mjs`: real Keycloak token, real cluster, our connector, real OpenAI, 46 checks incl. the review rule on Zeebe, saved validation and review of a generated-process instance | pass |
| Browser | login via Keycloak (PKCE), every screen, process run, template + BPMN uploaded to Camunda Hub | pass |

What the tests caught (worth knowing):
- `[for n in [...] return ...][item != null]` is a *list containing a list* in FEEL, the filter did not apply: write `(for ...)[...]`.
- The connector's metadata field is `tokenUsage`, not `totalTokenUsage`; a stub with the wrong name hid it from the unit tests, the e2e found it.
- Carbon's `InlineNotification` throws if its subtitle holds a link: blank page. An error boundary now catches render errors.

## Run and test

```bash
cd services/leo-idp-hub
docker run --rm -v "$PWD":/src -v leo-m2:/root/.m2 -w /src maven:3.9-eclipse-temurin-21 mvn -B test   # 21 tests (also run by the Docker build)
cd frontend && npm install --workspaces=false && npm run dev       # UI on :5173, proxies /api to :8080
```

```bash
set -a; . .creds/.env.platform; . .creds/.env.cf-access.camunda-agent; set +a
node services/leo-idp-hub/e2e/e2e.mjs            # against https://camunda-leo-idp-hub.leo6103.com
scripts/redeploy.sh                  # rebuild + restart only this service on the VPS
```

Deployed on the VPS as `camunda-leo-idp-hub.leo6103.com` (public, Keycloak login), see `platform/README.md`.
Runs in about 330 MB (JVM capped at 400 MB) plus 60 MB for its Postgres.

## Known limits (PoC)
- Backend client has the admin role on the cluster (TODO: least privilege).
- Documents live in Postgres; the cluster's document store is in-memory, so each extraction re-uploads.
- No per-user ownership: every logged-in user sees every project.
- Hub sync is one-way and append-only: deleting a project here leaves its template in Hub; editing the file in Hub is overwritten by the next publish.
- Only PDFs were exercised end to end (images are accepted and sent to the same connector, not tested).
- No audit trail of who changed fields, no approval step before publishing, no per-field confidence (the LLM extraction does not return one).
