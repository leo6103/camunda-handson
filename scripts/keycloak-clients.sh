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
rpa-worker RPA_WORKER_CLIENT_SECRET
leo-idp-hub-backend LEO_IDP_HUB_CLIENT_SECRET
leo-idp-connector LEO_IDP_CONNECTOR_CLIENT_SECRET"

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

# leo-idp-hub front end: public client (authorization code + PKCE), same realm, so one login for Hub, Operate and leo-idp-hub.
LH_URL=https://camunda-leo-idp-hub.leo6103.com
lh_body=$(jq -n --arg u "$LH_URL" '{clientId:"leo-idp-hub", name:"Leo IDP Hub", enabled:true, protocol:"openid-connect",
  publicClient:true, standardFlowEnabled:true, directAccessGrantsEnabled:false, implicitFlowEnabled:false,
  redirectUris:[($u+"/*"),"http://localhost:5173/*"], webOrigins:[$u,"http://localhost:5173"],
  attributes:{"pkce.code.challenge.method":"S256","post.logout.redirect.uris":($u+"/*")}}')
lh_uuid=$(kc GET "/clients?clientId=leo-idp-hub" | jq -r '.[0].id // empty')
if [ -z "$lh_uuid" ]; then kc POST /clients -d "$lh_body" >/dev/null && echo "keycloak client leo-idp-hub: created"
else kc PUT "/clients/$lh_uuid" -d "$lh_body" >/dev/null && echo "keycloak client leo-idp-hub: updated"; fi

# leo-idp-hub end-to-end tests: a service account (no user password involved) whose tokens carry the audience
# leo-idp-hub, so the backend accepts them exactly like a browser login.
e2e_secret="${LEO_IDP_HUB_E2E_SECRET:?LEO_IDP_HUB_E2E_SECRET missing in .creds/.env.platform}"
e2e_body=$(jq -n --arg s "$e2e_secret" '{clientId:"leo-idp-hub-e2e", name:"leo-idp-hub e2e tests", enabled:true, protocol:"openid-connect",
  publicClient:false, secret:$s, serviceAccountsEnabled:true, standardFlowEnabled:false, directAccessGrantsEnabled:false,
  protocolMappers:[{name:"audience leo-idp-hub", protocol:"openid-connect", protocolMapper:"oidc-audience-mapper",
    config:{"included.custom.audience":"leo-idp-hub","access.token.claim":"true","id.token.claim":"false"}}]}')
e2e_uuid=$(kc GET "/clients?clientId=leo-idp-hub-e2e" | jq -r '.[0].id // empty')
if [ -z "$e2e_uuid" ]; then kc POST /clients -d "$e2e_body" >/dev/null && echo "keycloak client leo-idp-hub-e2e: created"
else kc PUT "/clients/$e2e_uuid" -d "$(echo "$e2e_body" | jq 'del(.protocolMappers)')" >/dev/null && echo "keycloak client leo-idp-hub-e2e: updated"; fi

# Hub talks to the cluster with the *user's* token (cluster authentication BEARER_TOKEN) - including
# its background job worker that collects IDP extraction results. With the realm default of 5 min,
# that worker starts failing (UNAUTHENTICATED: Invalid bearer token) and Hub spins on "Extracting...".
# Give only Hub's client (web-modeler) a 1 h access token.
HUB_UUID=$(kc GET "/clients?clientId=web-modeler" | jq -r '.[0].id // empty')
if [ -n "$HUB_UUID" ]; then
  kc GET "/clients/$HUB_UUID" | jq '.attributes["access.token.lifespan"]="3600"' | kc PUT "/clients/$HUB_UUID" -d @- >/dev/null \
    && echo "keycloak client web-modeler: access token lifespan 3600s"
fi

# leo-idp-hub-sync: created by Identity from platform/.identity/application.yaml (component-presets.webmodeler.applications),
# which also grants it create/read/update/delete:* on Hub's public API. Identity does not always take the secret from the
# preset (a missing env var leaves the literal "${...}"), so pin it here to the one leo-idp-hub is given.
sync_uuid=$(kc GET "/clients?clientId=leo-idp-hub-sync" | jq -r '.[0].id // empty')
if [ -n "$sync_uuid" ]; then
  kc GET "/clients/$sync_uuid" | jq --arg s "${HUB_SYNC_CLIENT_SECRET:?HUB_SYNC_CLIENT_SECRET missing}" '.secret=$s' | kc PUT "/clients/$sync_uuid" -d @- >/dev/null \
    && echo "keycloak client leo-idp-hub-sync: secret pinned"
else echo "WARN: keycloak client leo-idp-hub-sync not found (restart identity so it creates it from the preset)"; fi
