# platform/ — the Camunda 8.10 stack that runs on the VPS

Base files are copied from `camunda-distributions/docker-compose/versions/camunda-8.10`
(commit in `UPSTREAM`, upstream notes in `UPSTREAM-README.md`). Edit them here; to see what we
changed vs upstream: `diff -r upstream/camunda-distributions/docker-compose/versions/camunda-8.10 platform`.

| File | What it is |
|---|---|
| `docker-compose-full.yaml` | Orchestration (Zeebe+Operate+Tasklist+Admin), Connectors, Optimize, Elasticsearch, Identity, Keycloak, Hub |
| `docker-compose-hub.yaml` | Hub + Identity + Keycloak only |
| `docker-compose.yaml` | Lightweight: Orchestration + Connectors, no auth server |
| `docker-compose.dev.yaml` | Our old single-node dev cluster (H2, no auth), for running services/ locally |
| `docker-compose.tunnel.yaml` | Add-on: cloudflared for the `camunda-hetzner` tunnel |
| `.env.example` | Versions, client secrets, DB passwords. Copy to `.env` (gitignored) and change every `demo-*`/`admin` value |

## Public hostnames (tunnel `camunda-hetzner`, already created, DNS already pointing at it)

| Hostname | Container:port | Used for |
|---|---|---|
| `camunda.leo6103.com` | `orchestration:8080` | Operate, Tasklist, Admin, REST `/v2` |
| `camunda-hub.leo6103.com` | `hub:8081` | Hub (Web Modeler, Catalog). Public, Keycloak login |
| `camunda-ws.leo6103.com` | `hub-websockets:8060` | Hub realtime collaboration (browser websocket) |
| `camunda-auth.leo6103.com` | `keycloak:18080` | OIDC login (`/auth/realms/camunda-platform`, public). `/auth/admin` (admin console) is public too, protected only by the Keycloak admin password |
| `camunda-identity.leo6103.com` | `identity:8084` | Management Identity |
| `camunda-docs.leo6103.com` | `camunda-docs:8080` | The public write-up (`services/docs-site`, Docusaurus + nginx); visits: `scripts/docs-visits.sh` |
| `camunda-pitch.leo6103.com` | `camunda-docs:8080` | Same write-up under a second name (was a placeholder Cloudflare Worker `camunda-pitch`; its custom domain was removed 2026-12-08, the Worker script is left unused) |
| `camunda-leo-idp-hub.leo6103.com` | `leo-idp-hub:8080` | Self-built IDP hub (`services/leo-idp-hub`), logs in with the same Keycloak realm. Public |
| `camunda-erp.leo6103.com` | `legacy-erp:8080` | Fake legacy web ERP the RPA bot posts invoices into (`services/legacy-erp`, user `clerk`, password `LEGACY_ERP_PASSWORD` in `.creds/.env.platform`). **Behind Cloudflare Access** |
| ~~`camunda-mail.leo6103.com`~~ | `mailpit:8025` | not routed (see below) |

## Deploy (`docker-compose.vps.yaml`)

```bash
scripts/deploy.sh            # sync platform/ to /opt/camunda on the VPS, build .env, pull, up -d
scripts/deploy.sh --no-pull
```

What the VPS file changes vs `docker-compose-full.yaml`:
- No Optimize / Elasticsearch (RAM); Orchestration uses H2 (`camunda.data.secondary-storage.type: rdbms`), ES exporter removed.
- No public ports; loopback only for debugging (`127.0.0.1:8080`, `:26500`, `:9600`). Everything public goes through the tunnel.
- Keycloak: `KC_HOSTNAME=https://camunda-auth.leo6103.com/auth` + `KC_HOSTNAME_BACKCHANNEL_DYNAMIC=true`,
  so tokens carry the public issuer while containers call `http://keycloak:18080`.
- `.identity/application.yaml` also declares the M2M application `leo-idp-hub-sync` (component preset `webmodeler`) with create/read/update/delete:* on Hub's public API (`web-modeler-public-api`); leo-idp-hub uses it to publish templates into Hub (see `services/leo-idp-hub/README.md`). Hub reads these permissions from Identity per token, so Keycloak alone is not enough.
- Browser URLs in `.hub/`, `.identity/`, `.orchestration/` rewritten to the `camunda-*.leo6103.com` hostnames.
- Identity does **not** mount the `identity-hub-config` from `docker-compose-hub.yaml`: it redefines the
  `orchestration` client as M2M and breaks the Operate/Tasklist browser login (`Standard flow is disabled`).
- Secrets: `.creds/.env.platform` (generated on first deploy). Lines starting `IDP_` are connector secrets:
  deploy.sh writes them as `CONNECTORS_SECRET_IDP_*` into `.env.connectors`, read only by `connectors`,
  so changing them restarts only that container (changing the shared `.env` recreates the whole stack). Login user `leo`, password `DEMO_USER_PASSWORD` (the variable kept its old name).
- Mailpit is not routed publicly (it shows every mail Hub sends). Open it with
  `ssh -L 8025:localhost:8025 leo-hetzner-vps-01` + `docker exec`… or re-add the route behind Cloudflare Access.

- Machine clients get least privilege: e.g. a job worker needs only `PROCESS_DEFINITION:UPDATE_PROCESS_INSTANCE`
  on its process to activate/complete/fail jobs (it cannot start instances or deploy).

### Adding another machine client
1. Add `<client-id> <SECRET_VAR>` to `CLIENTS` in `scripts/keycloak-clients.sh` and the secret name to the
   `for k in ...` list in `scripts/deploy.sh` (generated into `.creds/.env.platform`).
2. Grant what it may do in `.orchestration/application.yaml` -> `camunda.security.initialization.authorizations`
   (`ownerType: CLIENT`, `ownerId: <client-id>`).
3. `scripts/deploy.sh` (creates the client) and restart `orchestration` (applies the authorization).
  Verified 2026-12-04: process deployed from Hub, instance ran Validate -> ... -> End_Completed.

TODO: backups of the `orchestration`, `postgres`, `postgres-hub` volumes; Optimize when RAM allows.

## Hub IDP (verified 2026-12-04)

Hub's IDP projects work on this stack with provider **OpenAI compatible**:
- `.creds/.env.platform`: `IDP_OPENAI_COMPATIBLE_ENDPOINT=https://api.openai.com/v1` and
  `IDP_OPENAI_COMPATIBLE_HEADERS={"Authorization":"Bearer sk-..."}` (JSON, not the bare key).
- In Hub, type the model as `gpt-4.1` ("Use ..."): the preset `openai/gpt-4.1` is an OpenRouter-style id.
- The key is a **platform** secret: every IDP project and every process on this cluster bills to it.
  Per-customer keys would need tenant-aware connector secrets (`CONNECTORS_SECRET_<tenant>_IDP_...`).
- Engine "Fast extract" (PDFBox) reads only text PDFs; scans need Multimodal or a cloud OCR engine.
- Documents sit in the in-memory document store: lost on restart. TODO: S3/MinIO store.
- Connector failures surface in Hub only as "Could not extract"; the reason is in
  `docker logs connectors` (IDP logging is at DEBUG).
- Published: IDP project "Supplier invoice extraction" → template "Invoice header fields" v1.0
  (workspace Order Operations; fields invoiceNumber, totalAmount; 1 test case, 100%). It shows up in
  the modeler's "Create element" search; apply it to a task and map `input.document` to a document variable.
- **Hub IDP stuck on "Extracting..."** ([ISSUE-001](../docs/issues/ISSUE-001-hub-idp-extracting-stuck-token-expiry.md)):
  Hub's job worker `idpExtractionProcessComplete` uses the token of the user who triggered the extraction and is only
  recreated when it is older than 5 minutes, not when its token expires. Mitigation: `scripts/keycloak-clients.sh`
  gives client `web-modeler` 1 h access tokens. If it still happens: cancel the stuck
  `unstructured_document_extraction_process` instance, reload Hub (accept "Navigate" in the leave dialog), retry after
  5 minutes. Root fix belongs in Hub (closed source).


## Monitoring: runtime IDP metrics (Prometheus + Grafana)

`prometheus` and `grafana` in `docker-compose.vps.yaml`, config in `.monitoring/` (all as code: scrape config, alert
rules, datasource, dashboard). Grafana: https://camunda-grafana.leo6103.com (public, anonymous viewer;
admin password `GRAFANA_ADMIN_PASSWORD` in `.creds/.env.platform`, shipped in its own `.env.grafana` so the platform
`.env` does not change). Prometheus has no public route.

| Metric | Source | Query |
|---|---|---|
| Failed runs | leo-idp-connector | `leo_idp_extractions_total{outcome="failed"}` by `error` |
| STP | leo-idp-hub, from the engine's element statistics of each generated process | `leo_idp_process_documents{route="straight_through"}` / `{route=~"straight_through\|review"}` |
| Tokens | leo-idp-connector | `leo_idp_tokens_total{kind}` |
| Cost per template | leo-idp-connector | `leo_idp_cost_usd_total` by `template_id` |

Dashboard "Leo IDP runtime": variables Template and Source (runtime by default, design = the hub's test runs).
Stats and the per-template table are exact totals for the time range, `((m - m offset $__range) >= 0) or m` per series:
plain `increase()` loses the first value of a series that starts inside the range (every new template) and
extrapolates to fractions. The graphs use `increase()` per interval. STP is an engine total (all time).

Alerts (`.monitoring/rules.yml`): failure rate > 20% in 15 min (at least 3 runs), STP < 50% (at least 5 documents),
metrics not scraped for 2 min. Shown in the dashboard's "Firing alerts" table; no notifier yet (TODO).

Verification: `services/leo-idp-hub/e2e/metrics-e2e.mjs` runs the corpus in `services/leo-idp-hub/e2e/corpus/manifest.json`
(each document with the route and error code it must produce) through a process built from a new template, then compares
the engine's own record of those instances (route, `extractionErrorCode`, `extractionMetadata` tokens and cost) with the
services' endpoints, with Prometheus and with the dashboard's expressions in Grafana, and checks that both alerts fire.

| Document | Expected | Why |
|---|---|---|
| acme, globex, soylent invoices | Data extracted | clean invoices with a text layer |
| hooli delivery note, twice | Review | no invoice number or total: required fields missing |
| `vandelay-corrupt-scan.pdf` | Review, `PDF_UNREADABLE` | 80 bytes of junk with a PDF header |
| `corpus/globex-INV-1001-scan.pdf` | Review, `NO_TEXT_LAYER` | the invoice as an image inside a PDF (a scan), Fast extract engine |
| `corpus/globex-INV-1001-photo.png` | Review, `UNSUPPORTED_DOCUMENT` | a photo; the Fast extract engine reads PDFs only |
| acme invoice in a copy of the process with model `gpt-4.1-does-not-exist` | Review, `OPENAI_ERROR` | OpenAI answers 404; deployed straight to the cluster, so it counts for the template but not in STP |

Found by it: `increase()` lost the first value of every new series, so the dashboard showed 1.457 runs instead of 6 and
the failure alert never fired for a new template (each error code is a new series born at 1). Stats, table and the
failure rule use the per-series delta instead. Prometheus mounts `.monitoring/` as a directory: a single-file mount kept
the old rules after rsync (new inode).

## Backups

`scripts/backup.sh` copies the three databases that hold work (leo-idp-hub, Camunda Hub, Keycloak) and the docs
visit log to `backups/<UTC time>/` on this machine (gitignored: password hashes and client secrets). Restore commands
are at the top of the script. The leo-idp-hub demo can also be rebuilt from the repo with
`node processes/invoice-intake/seed.mjs --reset`.

## Public guest account

`guest` / `guest`, written on camunda-docs.leo6103.com. Read-only everywhere; `scripts/guest-account.sh` creates or
repairs it (Keycloak user and roles, orchestration role `guest-viewer`, Camunda Hub workspace viewer).
