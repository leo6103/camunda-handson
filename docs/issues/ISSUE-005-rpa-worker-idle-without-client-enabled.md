# ISSUE-005 RPA worker starts "healthy" but never takes a job (self-managed)

| | |
|---|---|
| Area | RPA worker configuration |
| Versions | rpa-worker 1.3.3 container |
| Severity | High for first-time setup: everything looks up, jobs stay unclaimed, no error anywhere |
| Status | Fixed in our compose; product fix proposed |

## Symptom

With all connection settings present (`CAMUNDA_CLIENT_MODE=selfmanaged`, REST/gRPC addresses, OIDC client id and
secret, token URL, audience) the worker starts, passes its Python and Robot checks, listens on 36227, and logs:

```
"Performing startup check" ... ZeebeStartupCheck
"Zeebe check skipped as client is not enabled"
```

No poller starts. Process instances wait at the RPA task forever; Operate shows the job as created, nothing else.

Logs: [issue-005-before-worker.log](media/issue-005-before-worker.log) (temporary container without the flag) vs
[issue-005-after-worker.log](media/issue-005-after-worker.log) (`Checking Zeebe connection` →
`Accepting Zeebe jobs for tags [legacy-erp]`).

## Reproduce

```bash
ssh leo-hetzner-vps-01 'cd /opt/camunda && docker run -d --name rpa-worker-repro005 --network camunda-platform \
  --env-file .env.rpa -e CAMUNDA_CLIENT_MODE=selfmanaged -e CAMUNDA_CLIENT_RESTADDRESS=http://orchestration:8080 \
  -e CAMUNDA_CLIENT_GRPCADDRESS=http://orchestration:26500 -e CAMUNDA_CLIENT_AUTH_METHOD=oidc \
  -e CAMUNDA_CLIENT_AUTH_TOKENURL=http://keycloak:18080/auth/realms/camunda-platform/protocol/openid-connect/token \
  -e CAMUNDA_CLIENT_AUTH_CLIENTID=rpa-worker -e CAMUNDA_CLIENT_AUTH_AUDIENCE=orchestration-api \
  -e CAMUNDA_RPA_ZEEBE_WORKERTAGS=repro-005 rpa-worker:local; sleep 30; docker logs rpa-worker-repro005 | grep -o "Zeebe check[^\"]*"; docker rm -f rpa-worker-repro005'
```

## Root cause

The worker gates the whole Zeebe client on `camunda.client.enabled` (default false in the container). The
self-managed snippet in the README shows the flag, but the Docker example and the docs page on connecting a worker
do not make it stand out, and setting mode/addresses/credentials does not imply it.

## Fix (what we did)

`platform/docker-compose.vps.yaml`, service `rpa-worker`: `CAMUNDA_CLIENT_ENABLED: "true"`. Plus, for the client:
role `rpa` (RESOURCE:READ, PROCESS_DEFINITION:UPDATE_PROCESS_INSTANCE) and `DOCUMENT:CREATE` (screenshots), in
`platform/.orchestration/application.yaml`.

## Proposed product fix

1. If any `camunda.client.*` connection property is set, enable the client (or fail fast: "client settings found
   but camunda.client.enabled=false").
2. Report "not connected to a cluster" on `/actuator/health` so container orchestrators and Hub can see it.
3. Log at WARN, not INFO, when the worker will never take jobs.
