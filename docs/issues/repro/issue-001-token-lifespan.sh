#!/usr/bin/env bash
# Set the access token lifespan of Keycloak client web-modeler (Hub) - used to reproduce ISSUE-001.
#   issue-001-token-lifespan.sh 120    # reproduce: Hub's IDP job worker outlives its token
#   issue-001-token-lifespan.sh 3600   # the mitigation that scripts/keycloak-clients.sh applies
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../../.." && pwd)"
secs=${1:?seconds}
set -a; . "$ROOT/.creds/.env.platform"; . "$ROOT/.creds/.env.cf-access.camunda-agent"; set +a
KC=https://camunda-auth.leo6103.com/auth; CFA=(-H "CF-Access-Client-Id: $CF_ACCESS_CLIENT_ID" -H "CF-Access-Client-Secret: $CF_ACCESS_CLIENT_SECRET")
T=$(curl -sf "${CFA[@]}" "$KC/realms/master/protocol/openid-connect/token" --data-urlencode grant_type=password \
  --data-urlencode client_id=admin-cli --data-urlencode "username=$KEYCLOAK_ADMIN_USER" --data-urlencode "password=$KEYCLOAK_ADMIN_PASSWORD" | jq -r .access_token)
A="$KC/admin/realms/camunda-platform"
id=$(curl -sf "${CFA[@]}" -H "Authorization: Bearer $T" "$A/clients?clientId=web-modeler" | jq -r '.[0].id')
curl -sf "${CFA[@]}" -H "Authorization: Bearer $T" "$A/clients/$id" | jq --arg s "$secs" '.attributes["access.token.lifespan"]=$s' \
  | curl -sf -X PUT "${CFA[@]}" -H "Authorization: Bearer $T" -H 'content-type: application/json' "$A/clients/$id" -d @- && echo "web-modeler access.token.lifespan=$secs"
