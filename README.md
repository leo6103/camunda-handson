# camunda-handson

Self-hosted Camunda 8.10 (Orchestration + Hub + Identity/Keycloak + Connectors) on our own VPS,
built from upstream source where we want to change behaviour, served through a Cloudflare Tunnel.

```bash
scripts/fetch-upstream.sh        # clone camunda, connectors, camunda-distributions at the pinned tags
npm run dev:up                   # lightweight local cluster (no auth) at http://localhost:8080/operate
```

## Layout

| Path | What |
|---|---|
| `upstream/` | Upstream sources (gitignored). Pins in `scripts/upstream.lock`. Our work goes on branch `leo/<tag>` in each clone |
| `patches/` | Our upstream commits as patch files (`scripts/export-patches.sh`); `fetch-upstream.sh` re-applies them |
| `platform/` | Compose stack for the VPS, based on camunda-distributions 8.10 (see `platform/README.md`) |
| `services/leo-idp-connector` | Our own IDP connector `leo:idp-extract:1` (evidence, verified quotes, per-field confidence), standalone runtime |
| `services/leo-idp-hub` | Self-built IDP hub (Spring Boot + React/Carbon, Keycloak login): design, test, publish templates and build processes with them. PoC, see its README |
| `services/docs-site` | The public write-up at camunda-docs.leo6103.com (one page, Docusaurus) |
| `services/legacy-erp` | Fake 2003-era web ERP with no API, target of the RPA bot |
| `services/rpa-worker` | Camunda RPA worker image + Chrome |
| `processes/invoice-intake` | The demo: supplier invoices, the test corpus (`samples/`, `corpus.json`), the seed script that builds the "Supplier invoice" template in leo-idp-hub and its minimal process, and the RPA step kept for later (`rpa/`) |
| `scripts/` | Fetch upstream, export patches, (next) build images and deploy |
| `docs/` | Architecture notes, OSS vs Hub map |
| `.creds/` | Secrets (gitignored): Cloudflare token, tunnel token, legacy deploy env |
| `.claude/skills/camunda-infra` | How agents reach the VPS, Hetzner and Cloudflare (`cf.sh` helper) |

## What can be modified

| Component | Source | Notes |
|---|---|---|
| Zeebe, Operate, Tasklist, Admin, REST v2, Optimize | `upstream/camunda` (tag 8.10.13) | Java 21 + Maven (`./mvnw`) |
| Connectors runtime / SDK | `upstream/connectors` (tag 8.10.11) | |
| Hub (Web Modeler, Catalog, IDP), Management Identity | **closed source**, images only | configure, not modify |
| Keycloak, Postgres, Mailpit | public images | configure |

## Deploy target

VPS `leo-hetzner-vps-01` (Hetzner cpx32, x86_64, 4 vCPU, 7.6 GB). No inbound ports: Cloudflare Tunnel
`camunda-hetzner` routes `camunda.leo6103.com`, `camunda-hub.`, `camunda-ws.`, `camunda-auth.`,
`camunda-identity.`, `camunda-mail.` to containers. Details in `.claude/skills/camunda-infra/SKILL.md`.
