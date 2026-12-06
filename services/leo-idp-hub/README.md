# leo-idp-hub

A self-built IDP hub (PoC) on top of Camunda 8.10, to prove that a hub we run ourselves can **save an extraction
template and use it in a new process**. Spring Boot 3.5 (Java 21) + React 19 with Carbon (the design system of Camunda
Hub), login through the same Keycloak realm as Hub/Operate.

## What it does (OpenAI features only)

| Hub screen | leo-idp-hub |
|---|---|
| IDP projects | create with model (gpt-4.1, gpt-4.1-mini, gpt-4o, gpt-4o-mini) and engine (Fast extract = PDFBox text, Multimodal) |
| Upload documents | PDF / images, stored in the hub's Postgres |
| Extract data | fields = name + **type** (string, number, date, boolean) + prompt + required; *Extract document* runs the cluster's IDP connector; expected values; *Save as test case* |
| Validate extraction | re-runs all test cases, per-field pass/fail and accuracy |
| Versions / Publish | versioned element template (JSON), download for Desktop Modeler / Camunda Hub |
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
Zeebe -> job io.camunda:idp-unstructured-connector-template:1 -> connectors runtime -> OpenAI
        (secrets {{secrets.IDP_OPENAI_COMPATIBLE_*}}: the hub holds no LLM key)
```

Design choices that differ from Camunda Hub:
- **No job worker in the hub.** Test extraction starts an instance with `awaitCompletion` and reads the variables
  from the response, so there is nothing to expire (Hub's worker holds a user token: docs/issues/ISSUE-001).
- **Typed fields.** The type adds a hint to the prompt and the template's result expression coerces the answer
  (number, ISO date, boolean) and lists missing required fields in `extractionMissingFields`. The same rules exist in
  Java for design-time results; `TemplateFeelTest` runs the real FEEL engine on both.
- **Templates in the hub's own DB**, versioned; the process generator rebuilds the field list from the published
  template, so later edits to the project never change a deployed process.

## Proof that it works

Recorded walkthrough: [walkthrough.mp4](../../docs/leo-idp-hub/media/walkthrough.mp4) (create project, upload, typed
fields, extract, test cases, validate 6/6, publish v1, create + deploy process, run it, then the same template and
BPMN loaded into the real Camunda Hub). Screens:
[extract](../../docs/leo-idp-hub/media/extract.jpg), [validate](../../docs/leo-idp-hub/media/validate.jpg),
[process run](../../docs/leo-idp-hub/media/process-run.jpg),
[Camunda Hub shows "Template: Applied"](../../docs/leo-idp-hub/media/camunda-hub-template-applied.jpg).
Generated artifacts in [docs/leo-idp-hub/artifacts](../../docs/leo-idp-hub/artifacts).

| Level | What | Result |
|---|---|---|
| Unit | 13 FEEL cases (the generated result expression evaluated by the real FEEL engine vs the Java normaliser), template and BPMN structure, snapshot of a published version, value matching | pass |
| Integration | whole design loop over HTTP with H2, JWT and a stubbed cluster | pass (21 tests, run in the Docker build) |
| End to end | `e2e/e2e.mjs`: real Keycloak token, real cluster, real OpenAI, 28 checks | pass |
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
scripts/redeploy-leo-idp-hub.sh                  # rebuild + restart only this service on the VPS
```

Deployed on the VPS as `camunda-leo-idp-hub.leo6103.com` (behind Cloudflare Access), see `platform/README.md`.
Runs in about 330 MB (JVM capped at 400 MB) plus 60 MB for its Postgres.

## Known limits (PoC)
- Backend client has the admin role on the cluster (TODO: least privilege).
- Documents live in Postgres; the cluster's document store is in-memory, so each extraction re-uploads.
- No per-user ownership: every logged-in user sees every project.
- Pushing a template into Camunda Hub is manual (download JSON, upload, publish; works, see the screenshot above).
- Only PDFs were exercised end to end (images are accepted and sent to the same connector, not tested).
- No audit trail of who changed fields, no approval step before publishing, no per-field confidence (the LLM extraction does not return one).
