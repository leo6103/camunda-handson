#!/usr/bin/env bash
# The public read-only account written on camunda-docs.leo6103.com: guest / guest (GUEST_PASSWORD to change).
# Idempotent: run again after a reset. What "read-only" means in each app:
#   Keycloak         user guest, realm roles Hub (may log into Camunda Hub) + leo-idp-hub-readonly
#   leo-idp-hub      leo-idp-hub-readonly: every screen, no change, no extraction (SecurityConfig, ReadOnly)
#   Operate/Tasklist role guest-viewer: open both apps, read processes, instances, decisions, user tasks, documents;
#                    nothing about users, authorizations, secrets or audit logs, and no action
#   Camunda Hub      member of workspace "Order Operations" as viewer
#   Grafana          anonymous viewer already
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
set -a; . "$ROOT/.creds/.env.platform"; . "$ROOT/.creds/.env.cf-access.camunda-agent"; set +a
GUEST_PASSWORD="${GUEST_PASSWORD:-guest}"   # public on purpose: the account can only look
GUEST_EMAIL=guest@leo6103.com
KC="${KC_URL:-https://camunda-auth.leo6103.com/auth}"
REALM=camunda-platform
CFA=(-H "CF-Access-Client-Id: $CF_ACCESS_CLIENT_ID" -H "CF-Access-Client-Secret: $CF_ACCESS_CLIENT_SECRET")

echo "== Keycloak"
ADMIN=$(curl -sf "${CFA[@]}" "$KC/realms/master/protocol/openid-connect/token" --data-urlencode grant_type=password \
  --data-urlencode client_id=admin-cli --data-urlencode "username=$KEYCLOAK_ADMIN_USER" --data-urlencode "password=$KEYCLOAK_ADMIN_PASSWORD" | jq -r .access_token)
kc(){ local m=$1 p=$2; shift 2; curl -s -X "$m" "${CFA[@]}" -H "Authorization: Bearer $ADMIN" -H 'content-type: application/json' "$KC/admin/realms/$REALM$p" "$@"; }
[ "$(kc GET /roles/leo-idp-hub-readonly | jq -r .name)" = leo-idp-hub-readonly ] \
  || kc POST /roles -d '{"name":"leo-idp-hub-readonly","description":"leo-idp-hub: look, do not change or run"}' >/dev/null
ID=$(kc GET "/users?username=guest&exact=true" | jq -r '.[0].id // empty')
if [ -z "$ID" ]; then
  kc POST /users -d "$(jq -n --arg e "$GUEST_EMAIL" '{username:"guest",email:$e,emailVerified:true,firstName:"Guest",lastName:"Viewer",enabled:true}')" >/dev/null
  ID=$(kc GET "/users?username=guest&exact=true" | jq -r '.[0].id')
  echo "  created user guest"
fi
kc PUT "/users/$ID/reset-password" -d "$(jq -n --arg p "$GUEST_PASSWORD" '{type:"password",value:$p,temporary:false}')" >/dev/null
ROLES=$(jq -n --argjson a "$(kc GET /roles/Hub)" --argjson b "$(kc GET /roles/leo-idp-hub-readonly)" '[{id:$a.id,name:$a.name},{id:$b.id,name:$b.name}]')
kc POST "/users/$ID/role-mappings/realm" -d "$ROLES" >/dev/null
echo "  guest: $(kc GET "/users/$ID/role-mappings/realm" | jq -r '[.[].name] | join(", ")')"

echo "== Operate / Tasklist (orchestration authorizations, with the hub's admin client inside Docker)"
ssh leo-hetzner-vps-01 'docker exec -i leo-idp-hub sh -s' <<'EOS'
T=$(curl -fsS -d grant_type=client_credentials -d client_id=${CAMUNDA_CLIENT_ID:-leo-idp-hub-backend} -d "client_secret=$CAMUNDA_CLIENT_SECRET" -d audience=orchestration-api "$CAMUNDA_TOKEN_URL" | sed 's/.*"access_token":"\([^"]*\)".*/\1/')
api(){ curl -s -o /dev/null -w '%{http_code}' -X "$1" -H "Authorization: Bearer $T" -H 'content-type: application/json' "$CAMUNDA_REST_URL$2" ${3:+-d "$3"}; }
echo "  role: $(api POST /roles '{"roleId":"guest-viewer","name":"Guest viewer","description":"Public read-only demo account"}')"
grant(){ echo "  $1 $2: $(api POST /authorizations "{\"ownerId\":\"guest-viewer\",\"ownerType\":\"ROLE\",\"resourceType\":\"$1\",\"resourceId\":\"$2\",\"permissionTypes\":$3}")"; }
# a rerun answers 409 for what already exists
grant COMPONENT operate '["ACCESS"]'
grant COMPONENT tasklist '["ACCESS"]'
grant PROCESS_DEFINITION '*' '["READ_PROCESS_DEFINITION","READ_PROCESS_INSTANCE","READ_USER_TASK"]'
grant DECISION_DEFINITION '*' '["READ_DECISION_DEFINITION","READ_DECISION_INSTANCE"]'
grant DECISION_REQUIREMENTS_DEFINITION '*' '["READ"]'
grant USER_TASK '*' '["READ"]'
grant DOCUMENT '*' '["READ"]'
echo "  guest in role: $(api PUT /roles/guest-viewer/users/guest)"
EOS

echo "== Camunda Hub (workspace viewer)"
HT=$(curl -sf -d grant_type=client_credentials -d client_id=leo-idp-hub-sync -d "client_secret=$HUB_SYNC_CLIENT_SECRET" \
  "$KC/realms/$REALM/protocol/openid-connect/token" | jq -r .access_token)
HUB=https://camunda-hub.leo6103.com/api/v2
WS=$(curl -s -X POST -H "Authorization: Bearer $HT" -H 'content-type: application/json' "$HUB/workspaces/search" -d '{"filter":{}}' \
  | jq -r '.items[] | select(.name=="Order Operations") | .workspaceKey')
echo "  member: $(curl -s -o /dev/null -w '%{http_code}' -X POST -H "Authorization: Bearer $HT" -H 'content-type: application/json' \
  "$HUB/workspaces/$WS/members" -d "$(jq -n --arg e "$GUEST_EMAIL" '{email:$e,role:"viewer"}')")"
