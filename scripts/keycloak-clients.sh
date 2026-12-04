#!/usr/bin/env bash
# Create or update our own machine-to-machine Keycloak clients in realm camunda-platform.
# Idempotent: safe to run on every deploy (scripts/deploy.sh calls it).
#
# Each client: confidential, service account only (no browser login), and an audience mapper
# so its tokens carry aud=orchestration-api (Orchestration rejects tokens without it).
# What the client may DO inside Orchestration is set separately, in
# platform/.orchestration/application.yaml -> camunda.security.initialization.authorizations.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
set -a; . "$ROOT/.creds/.env.platform"; . "$ROOT/.creds/.env.cf-access.camunda-agent"; set +a
KC="${KC_URL:-https://camunda-auth.leo6103.com/auth}"
REALM=camunda-platform

# clientId  secret-variable
CLIENTS="order-workers ORDER_WORKERS_CLIENT_SECRET
rpa-worker RPA_WORKER_CLIENT_SECRET"

# /auth/admin and /auth/realms/master sit behind Cloudflare Access: pass with the agent service token.
CFA=(-H "CF-Access-Client-Id: $CF_ACCESS_CLIENT_ID" -H "CF-Access-Client-Secret: $CF_ACCESS_CLIENT_SECRET")
ADMIN_TOKEN=$(curl -sf "${CFA[@]}" "$KC/realms/master/protocol/openid-connect/token" \
  --data-urlencode grant_type=password --data-urlencode client_id=admin-cli \
  --data-urlencode "username=$KEYCLOAK_ADMIN_USER" --data-urlencode "password=$KEYCLOAK_ADMIN_PASSWORD" | jq -r .access_token)
kc(){ local m=$1 p=$2; shift 2; curl -sf -X "$m" "${CFA[@]}" -H "Authorization: Bearer $ADMIN_TOKEN" -H 'content-type: application/json' "$KC/admin/realms/$REALM$p" "$@"; }

echo "$CLIENTS" | while read -r cid var; do
  secret="${!var:?$var missing in .creds/.env.platform}"
  body=$(jq -n --arg id "$cid" --arg s "$secret" '{
    clientId: $id, name: $id, enabled: true, protocol: "openid-connect",
    publicClient: false, secret: $s, serviceAccountsEnabled: true,
    standardFlowEnabled: false, implicitFlowEnabled: false, directAccessGrantsEnabled: false,
    protocolMappers: [{
      name: "audience orchestration-api", protocol: "openid-connect", protocolMapper: "oidc-audience-mapper",
      config: {"included.custom.audience": "orchestration-api", "access.token.claim": "true", "id.token.claim": "false"}
    }]}')
  uuid=$(kc GET "/clients?clientId=$cid" | jq -r '.[0].id // empty')
  if [ -z "$uuid" ]; then
    kc POST /clients -d "$body" >/dev/null && echo "keycloak client $cid: created"
  else
    # protocolMappers are not replaced by PUT; keep the existing ones and update the rest.
    kc PUT "/clients/$uuid" -d "$(echo "$body" | jq 'del(.protocolMappers)')" >/dev/null && echo "keycloak client $cid: updated"
  fi
done

# Hub talks to the cluster with the *user's* token (cluster authentication BEARER_TOKEN) - including
# its background job worker that collects IDP extraction results. With the realm default of 5 min,
# that worker starts failing (UNAUTHENTICATED: Invalid bearer token) and Hub spins on "Extracting...".
# Give only Hub's client (web-modeler) a 1 h access token.
HUB_UUID=$(kc GET "/clients?clientId=web-modeler" | jq -r '.[0].id // empty')
if [ -n "$HUB_UUID" ]; then
  kc GET "/clients/$HUB_UUID" | jq '.attributes["access.token.lifespan"]="3600"' | kc PUT "/clients/$HUB_UUID" -d @- >/dev/null \
    && echo "keycloak client web-modeler: access token lifespan 3600s"
fi
