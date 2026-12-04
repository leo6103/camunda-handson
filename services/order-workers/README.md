# 06 — Order process workers (self-hosted, deployed)

Job workers for the **Ecommerce Order Process** (`Process_03mf8xx`), modelled in Camunda Web Modeler,
running on Camunda 8 self-managed on a Hetzner VPS, with the UI exposed to the internet via Cloudflare Tunnel.

This is the only project in the monorepo that **actually runs outside the local machine**. It exists to answer exactly one
question: *what does it take for a process whose state Camunda holds to actually get its work done?*
The answer is workers — and the things workers have to take care of themselves that tutorials usually skip: idempotency,
backoff, graceful shutdown, metrics.

```
┌─ internet ──────┐     ┌─ VPS (Hetzner) ─────────────────────────────────┐
│ camunda.leo6103 │────▶│ cloudflared ──▶ camunda:8080  (Zeebe+Operate)   │
│     .com        │     │                     ▲                            │
└─────────────────┘     │                     │ REST /v2 + basic auth      │
   (tunnel dials out,   │                  workers  ──▶ state/ledger.json  │
    no inbound port)    └─────────────────────────────────────────────────┘
```

## Process

| Element | Job type | What the worker does |
|---|---|---|
| `Task_Validate` | `validate-order` | missing field → `failJob(retries:0)` → **incident** |
| `Task_CheckInv` | `check-inventory` | returns `inStock` (read by the gateway), deducts stock idempotently |
| `Task_Pay` | `process-payment` | charges with an idempotency key |
| `Task_Ship` | `ship-order` | generates a tracking id |
| `Task_Confirm` | `send-confirmation` | sends mail (simulated) |
| `Task_Notify` | `notify-out-of-stock` | reports out of stock |

`Gateway_InStock`: the "Yes" branch is the **default flow**; the "No" branch has the condition `=inStock = false`.
So `check-inventory` **must** return `inStock` as a boolean — without it the FEEL expression fails and the
instance stops at an incident right at the gateway.

## Run locally

```bash
cd ../.. && npm run up          # local Camunda 8, no auth
cd projects/06-order-workers
node src/deploy-bpmn.js
LOG_FORMAT=pretty node src/main.js     # another terminal
```

```bash
node src/start-instance.js                      # happy path
node src/start-instance.js --in-stock false     # out-of-stock branch
node src/start-instance.js --no-amount          # incident at Validate order
node src/start-instance.js --simulate-lost-ack  # worker dies after charging
```

## Scenarios and what they mean

| Command | What happens | Concept |
|---|---|---|
| default | runs the whole Yes branch → `End_Completed` | happy path |
| `--in-stock false` | gateway takes the No branch → `End_Cancelled` | FEEL condition, default flow |
| `--no-amount` | job fails with `retries:0`, instance parks | **incident** — broken but not lost |
| `--simulate-lost-ack` | charges then does *not* ack; 30s later Zeebe hands the job out again; the second time the ledger already has the charge so it **does not charge again** | **at-least-once + idempotency** |

The last scenario is the reason this whole project exists. Camunda does not promise exactly-once; it promises at-least-once.
Exactly-once is something the *worker* has to create itself, by writing the side effect along with an idempotency key into its own
business DB (here `state/ledger.json`), not into Camunda.

## Deploy to VPS

> The `deploy/` folder referenced below now lives at `archive/06-deploy-single-node`; the current deploy is `platform/` + the `camunda-infra` skill.

```bash
ssh-add ~/.ssh/leo-hetzner-vps-01     # key has a passphrase, the agent must hold it
./deploy/deploy.sh
```

`deploy/docker-compose.yaml` runs 3 containers: `camunda` (8.10.12, H2, **basic auth enabled**),
`workers`, `cloudflared`. No container opens a port to the internet — Camunda only listens on
`127.0.0.1:8080` of the VPS, the only way in is the tunnel.

Secrets are in `deploy/.env.vps` (gitignored): the Operate admin password and the tunnel token.

## Operations: the two things that took the most time to set up

**Healthcheck**: the `camunda/camunda` image **has no `curl`**, only `wget`. And `/actuator` is on
management port **9600**, not 8080. With a wrong healthcheck, `workers` never starts because of
`depends_on: service_healthy`.

**Webapp login**: Operate login is `POST /login`, with CSRF. The token must be taken from the **response header**
`X-CSRF-TOKEN` of `GET /login` — that is the XOR-masked version. Taking it from the cookie of the same name will always give
`Invalid CSRF Token 'null'` because the cookie holds the raw version. Check script:

```bash
JAR=$(mktemp)
TOK=$(curl -s -o /dev/null -c $JAR -D - https://host/login | awk 'tolower($1)=="x-csrf-token:"{print $2}' | tr -d '\r')
curl -s -o /dev/null -w '%{http_code}\n' -X POST https://host/login -b $JAR -c $JAR \
  -H "X-CSRF-TOKEN: $TOK" --data-urlencode "username=admin" --data-urlencode "password=..."   # 204 = ok
```

**Changing the password**: `CAMUNDA_SECURITY_INITIALIZATION_USERS_0_PASSWORD` **only takes effect on the first
boot**, when the user does not exist yet. After that, editing the env changes nothing — the user is already in the DB. Change it via the API:

```bash
curl -X PUT http://127.0.0.1:8090/v2/users/admin -u admin:<current password> \
  -H 'content-type: application/json' \
  -d '{"name":"Admin","email":"admin@leo6103.com","password":"<new password>"}'
```

Remember to update `deploy/.env.vps` too, because the worker uses that same pair of creds. The change takes a few seconds to take effect.

## Configuration

`CAMUNDA_AUTH` decides how every REST call authenticates:

| Value | Use when | Also needs |
|---|---|---|
| `none` | local dev cluster | — |
| `basic` | self-managed (this VPS version) | `CAMUNDA_USERNAME`, `CAMUNDA_PASSWORD` |
| `oauth` | Camunda SaaS / OIDC | `CAMUNDA_OAUTH_URL`, `CAMUNDA_CLIENT_ID`, `CAMUNDA_CLIENT_SECRET` |

See `.env.example`. The `oauth` branch **has not run for real** (see Honest limits).

## Observability

- `GET :9464/metrics` — Prometheus text: `camunda_jobs_{activated,completed,failed}_total` per job type, `camunda_jobs_in_flight`, `camunda_poll_errors_total`.
- `GET :9464/health` — 503 when 5 consecutive polls fail; the Docker healthcheck reads this endpoint.
- JSON logs, one object per line (`LOG_FORMAT=pretty` for humans).

## Honest limits

- One replica. The ledger is a JSON file written via write-temp-then-rename; running 2 replicas breaks idempotency. To scale, switch `store.js` to Postgres with a unique constraint on the idempotency key.
- Single-node Camunda, H2, no backup. Enough to prove semantics, not production.
- The `oauth` branch is written to the client_credentials spec but **has not been tested against a real cluster**: Camunda Hub reported "Something went wrong" on every attempt to create a SaaS cluster (01/12/2026), so it moved to self-hosting. The `basic` and `none` parts have been tested.
- Business logic is simulated. What is real here is the failure semantics.
- **The admin password is set in `.creds/legacy-06-deploy.env.vps`** and Operate is open to the internet. Camunda's basic auth is the only
  layer of protection. To keep it up long-term, either set a strong password or enable Cloudflare Access in front of the tunnel
  to authenticate at the edge — then Camunda is no longer the only thing standing between the internet and the engine.
