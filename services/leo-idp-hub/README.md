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

## Run and test

```bash
cd services/leo-idp-hub
docker run --rm -v "$PWD":/src -v leo-m2:/root/.m2 -w /src maven:3.9-eclipse-temurin-21 mvn -B test   # 21 tests
cd frontend && npm install --workspaces=false && npm run dev       # UI on :5173, proxies /api to :8080
```

Deployed on the VPS as `camunda-leohub.leo6103.com` (behind Cloudflare Access), see `platform/README.md`.

## Known limits (PoC)
- Backend client has the admin role on the cluster (TODO: least privilege).
- Documents live in Postgres; the cluster's document store is in-memory, so each extraction re-uploads.
- No per-user ownership: every logged-in user sees every project.
- Pushing a template into Camunda Hub is manual (download JSON, upload, publish).
