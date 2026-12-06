# rpa-worker

Camunda RPA worker (`ghcr.io/camunda/rpa-worker:1.3.3`, Camunda License 1.0) with Google Chrome added,
so Robot Framework scripts can drive web apps headless. Runs on the VPS next to the cluster.

- Picks up jobs of type `camunda::RPA-Task::legacy-erp` (worker tag `legacy-erp`), one at a time.
- Authenticates as Keycloak client `rpa-worker` (role `rpa` in the cluster + `DOCUMENT:CREATE` so
  scripts can upload screenshots).
- Scripts get `LEGACY_ERP_URL`, `LEGACY_ERP_USER`, `LEGACY_ERP_PASSWORD` from the container environment
  (`.env.rpa` on the VPS, written by `scripts/deploy.sh` from `.creds/.env.platform`). The worker's
  secrets backend is the SaaS one, so env vars are the self-managed route.
- The script itself is deployed to the cluster as a `.rpa` resource (see `processes/invoice-intake/rpa`).
