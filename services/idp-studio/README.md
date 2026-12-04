# idp-studio — IDP building block (preview)

Where an IDP building block is designed and tested: define extraction fields, upload sample documents,
run extraction, evaluate against expected values, then publish an element template that any BPMN
service task in Hub can use.

**Status: preview.** UI only. Every action (upload, extract, evaluate, publish, save) is disabled and the
data on screen is sample data. Live at https://camunda-idp.leo6103.com (behind Cloudflare Access).

## Why a separate app and not inside Hub

Hub already has *IDP projects* (Upload → Extract → Evaluate → Publish), but Hub is closed source: we can
configure it, not change it. The open seam is the runtime: the `idp-extraction` connector in
`upstream/connectors/connectors/idp-extraction`. This studio produces exactly what that connector consumes:

| Studio concept | Connector contract |
|---|---|
| Field `{name, prompt}` | `input.taxonomyItems` item |
| Extraction kind | `input.extractionType` (`structured` / `unstructured`) |
| Provider | `baseRequest.type` + provider config (OpenAI-compatible, AWS, Azure, GCP) |
| Published building block | element template with task type `io.camunda:idp-extraction-connector-template:1` |

## Next steps (backend)

1. Extraction API: a small service that takes a document + fields and calls the connector logic
   (or the connectors runtime) against the chosen provider; wire **Extract** and **Run all test cases**.
2. Publish: push the generated template to Hub via the Hub public API (`web-modeler-public-api`).
3. Provider: an OpenAI-compatible provider pointing at a self-hosted model, patched in `upstream/connectors`.

## Run

```bash
npm install && npm run dev      # http://localhost:5173
```

Deployed by `scripts/deploy.sh` as service `idp-studio` in `platform/docker-compose.vps.yaml`.
