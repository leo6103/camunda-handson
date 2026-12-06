#!/usr/bin/env bash
# Deploy platform/ to the VPS: generate secrets once, build .env, sync, docker compose up.
#
#   scripts/deploy.sh               # sync + pull + up -d
#   scripts/deploy.sh --no-pull     # skip docker compose pull
#
# Secrets: .creds/.env.platform is created on first run with random values and reused after.
# The .env on the VPS = platform/.env.example + .creds/.env.platform + tunnel token.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
HOST="${HOST:-leo-hetzner-vps-01}"
REMOTE=/opt/camunda
CREDS="$ROOT/.creds/.env.platform"
PULL=1; [ "${1:-}" = "--no-pull" ] && PULL=0

rnd(){ openssl rand -hex "${1:-16}"; }
if [ ! -f "$CREDS" ]; then
  echo "==> generating $CREDS"
  ( umask 077; cat > "$CREDS" <<EOF
# Secrets for the platform/ stack on the VPS (generated $(date +%F)). Overrides platform/.env.example.
DEMO_USER_PASSWORD=$(rnd 12)
KEYCLOAK_ADMIN_USER=admin
KEYCLOAK_ADMIN_PASSWORD=$(rnd 16)
POSTGRES_PASSWORD=$(rnd 16)
HUB_DB_PASSWORD=$(rnd 16)
ORCHESTRATION_CLIENT_SECRET=$(rnd 16)
CONNECTORS_CLIENT_SECRET=$(rnd 16)
CONSOLE_CLIENT_SECRET=$(rnd 16)
OPTIMIZE_CLIENT_SECRET=$(rnd 16)
CAMUNDA_IDENTITY_CLIENT_SECRET=$(rnd 16)
HUB_PUSHER_KEY=$(rnd 12)
HUB_PUSHER_SECRET=$(rnd 16)
EOF
  )
fi

# Secrets added after the first run: append any that are missing.
grep -q '^RPA_API_TOKEN=' "$CREDS" || echo "RPA_API_TOKEN=$(rnd 32)" >> "$CREDS"   # worker API token: >= 32 random bytes
for k in ORDER_WORKERS_CLIENT_SECRET RPA_WORKER_CLIENT_SECRET LEGACY_ERP_PASSWORD LEO_IDP_HUB_CLIENT_SECRET LEO_IDP_HUB_DB_PASSWORD LEO_IDP_HUB_E2E_SECRET LEO_IDP_CONNECTOR_CLIENT_SECRET HUB_SYNC_CLIENT_SECRET GRAFANA_ADMIN_PASSWORD; do grep -q "^$k=" "$CREDS" || echo "$k=$(rnd 16)" >> "$CREDS"; done

ENV_TMP=$(mktemp); trap 'rm -f "$ENV_TMP"' EXIT
{
  cat "$ROOT/platform/.env.example"
  echo; echo "## --- VPS overrides (scripts/deploy.sh) ---"
  echo "HOST=camunda.leo6103.com"
  echo "KEYCLOAK_HOST=keycloak"
  echo "HUB_MAIL_FROM_ADDRESS=noreply@leo6103.com"
  grep -vE '^\s*(#|$)' "$CREDS" | grep -vE '^(IDP_|RPA_|LEGACY_ERP_|LEO_IDP_HUB_|LEO_IDP_CONNECTOR_|GRAFANA_)'
  grep -E '^TUNNEL_TOKEN=' "$ROOT/.creds/.env.tunnel.camunda-hetzner"
} > "$ENV_TMP"

echo "==> syncing platform/ to $HOST:$REMOTE"
ssh "$HOST" "mkdir -p $REMOTE"
rsync -az --delete --exclude .env --exclude .env.connectors --exclude .env.rpa --exclude .env.leohub --exclude .env.leoconnector --exclude .env.grafana --exclude camunda-data/ "$ROOT/platform/" "$HOST:$REMOTE/"
rsync -az --delete --exclude state/ --exclude node_modules/ --exclude dist/ --exclude target/ "$ROOT/services/" "$HOST:$REMOTE/services/"
scp -q "$ENV_TMP" "$HOST:$REMOTE/.env"
# Connector secrets: IDP_* in .creds/.env.platform -> CONNECTORS_SECRET_IDP_* (only the connectors container reads this file)
{ grep -E '^IDP_[A-Z_]+=.' "$CREDS" || true; } | sed 's/^/CONNECTORS_SECRET_/' | ssh "$HOST" "cat > $REMOTE/.env.connectors && chmod 600 $REMOTE/.env.connectors"
# RPA worker + legacy ERP secrets, in their own file so changing them restarts only those two containers
{ grep -E '^(LEGACY_ERP_PASSWORD)=' "$CREDS"
  sed -n 's/^RPA_WORKER_CLIENT_SECRET=/CAMUNDA_CLIENT_AUTH_CLIENTSECRET=/p; s/^RPA_API_TOKEN=/CAMUNDA_RPA_API_TOKEN=/p' "$CREDS"
} | ssh "$HOST" "cat > $REMOTE/.env.rpa && chmod 600 $REMOTE/.env.rpa"
# leo-idp-hub: DB password + its Camunda client secret, own file so only its two containers restart on change
{ echo "POSTGRES_PASSWORD=$(sed -n 's/^LEO_IDP_HUB_DB_PASSWORD=//p' "$CREDS")"
  echo "DB_PASSWORD=$(sed -n 's/^LEO_IDP_HUB_DB_PASSWORD=//p' "$CREDS")"
  echo "CAMUNDA_CLIENT_SECRET=$(sed -n 's/^LEO_IDP_HUB_CLIENT_SECRET=//p' "$CREDS")"
  echo "CAMUNDA_HUB_CLIENT_SECRET=$(sed -n 's/^HUB_SYNC_CLIENT_SECRET=//p' "$CREDS")"
} | ssh "$HOST" "cat > $REMOTE/.env.leohub && chmod 600 $REMOTE/.env.leohub"
# leo-idp-connector: only its Keycloak client secret (the OpenAI secrets come from .env.connectors)
{ echo "CONNECTOR_CLIENT_SECRET=$(sed -n 's/^LEO_IDP_CONNECTOR_CLIENT_SECRET=//p' "$CREDS")"
} | ssh "$HOST" "cat > $REMOTE/.env.leoconnector && chmod 600 $REMOTE/.env.leoconnector"
# Grafana: its admin password only
{ echo "GF_SECURITY_ADMIN_PASSWORD=$(sed -n 's/^GRAFANA_ADMIN_PASSWORD=//p' "$CREDS")"
} | ssh "$HOST" "cat > $REMOTE/.env.grafana && chmod 600 $REMOTE/.env.grafana"
ssh "$HOST" "chmod 600 $REMOTE/.env"

C="cd $REMOTE && docker compose -f docker-compose.vps.yaml"
[ $PULL = 1 ] && ssh "$HOST" "$C pull -q --ignore-buildable"
ssh "$HOST" "$C up -d --build --remove-orphans"
# Our own Keycloak clients (needs Keycloak up; harmless to re-run)
"$ROOT/scripts/keycloak-clients.sh" || echo "WARN: keycloak-clients.sh failed (Keycloak not ready yet?) - re-run it"
ssh "$HOST" "$C ps --format 'table {{.Name}}\t{{.Status}}'"
