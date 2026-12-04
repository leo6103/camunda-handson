#!/usr/bin/env bash
# Cloudflare helper for the camunda-hetzner tunnel and the leo6103.com zone.
# Reads creds from .creds/ and never prints secret values.
#
#   cf.sh verify                       token status
#   cf.sh tunnels                      all tunnels in the account + status
#   cf.sh status                       camunda-hetzner: status + connector origin IPs
#   cf.sh routes                       current ingress (hostname -> service)
#   cf.sh route <hostname> <service>   add or replace one route + upsert proxied CNAME
#   cf.sh unroute <hostname>           remove a route + delete its CNAME
#   cf.sh dns                          list DNS records in the zone
#   cf.sh access                       Access apps, policies, service tokens
#   cf.sh protect <hostname> <emails>  put Access in front of a hostname: email OTP for <emails> (comma
#                                      separated) + service token camunda-agent for scripts/agents
#   cf.sh unprotect <hostname>         remove the Access app for a hostname
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../../.." && pwd)"
set -a; . "$ROOT/.creds/.env.cloudflare.leo6103"; . "$ROOT/.creds/.env.tunnel.camunda-hetzner"; set +a
API=https://api.cloudflare.com/client/v4
api(){ local m=$1; shift; curl -sS -X "$m" -H "Authorization: Bearer $TOKEN" -H 'content-type: application/json' "$API$@"; }
ok(){ jq -c '{success, err: .errors[0].message}'; }
TUN="/accounts/$ACCOUNT_ID/cfd_tunnel/$TUNNEL_ID"

get_ingress(){ api GET "$TUN/configurations" | jq '.result.config.ingress // [{"service":"http_status:404"}]'; }
put_ingress(){ api PUT "$TUN/configurations" -d "$(jq -n --argjson i "$1" '{config:{ingress:$i}}')" | ok; }
upsert_cname(){
  local h=$1 rid body
  body=$(jq -n --arg n "$h" --arg c "$TUNNEL_ID.cfargotunnel.com" '{type:"CNAME",name:$n,content:$c,proxied:true}')
  rid=$(api GET "/zones/$ZONE_ID/dns_records?name=$h" | jq -r '.result[0].id // empty')
  if [ -n "$rid" ]; then api PUT "/zones/$ZONE_ID/dns_records/$rid" -d "$body" | ok; else api POST "/zones/$ZONE_ID/dns_records" -d "$body" | ok; fi
}

case "${1:-}" in
  verify)  api GET /user/tokens/verify | jq -c '{success, status: .result.status}' ;;
  tunnels) api GET "/accounts/$ACCOUNT_ID/cfd_tunnel?is_deleted=false" | jq -r '.result[] | "\(.status)\t\(.name)\t\(.id)"' ;;
  status)  api GET "$TUN" | jq -c '{name: .result.name, status: .result.status}'
           api GET "$TUN/connections" | jq -c '[.result[]? | {arch, run_at, origin_ips: ([.conns[].origin_ip]|unique)}]' ;;
  routes)  get_ingress | jq -r '.[] | "\(.hostname // "*")\t\(.service)"' ;;
  route)   h=${2:?hostname}; s=${3:?service, e.g. http://hub:8081}
           new=$(get_ingress | jq --arg h "$h" --arg s "$s" '[.[] | select(.hostname != $h and .hostname != null)] + [{hostname:$h, service:$s}] + [{service:"http_status:404"}]')
           echo "ingress: $(put_ingress "$new")"; echo "dns: $(upsert_cname "$h")" ;;
  unroute) h=${2:?hostname}
           new=$(get_ingress | jq --arg h "$h" '[.[] | select(.hostname != $h)]')
           echo "ingress: $(put_ingress "$new")"
           rid=$(api GET "/zones/$ZONE_ID/dns_records?name=$h" | jq -r '.result[0].id // empty')
           [ -n "$rid" ] && echo "dns: $(api DELETE "/zones/$ZONE_ID/dns_records/$rid" | ok)" ;;
  dns)     api GET "/zones/$ZONE_ID/dns_records?per_page=200" | jq -r '.result[] | "\(.type)\t\(.name)\t\(.content[0:50])\t\(if .proxied then "proxied" else "" end)"' ;;
  access)  echo "apps:   $(api GET "/accounts/$ACCOUNT_ID/access/apps" | jq -c '[.result[]? | {name, domain, policies: [.policies[]?.name]}]')"
           echo "tokens: $(api GET "/accounts/$ACCOUNT_ID/access/service_tokens" | jq -c '[.result[]? | {name, expires_at}]')"
           echo "idps:   $(api GET "/accounts/$ACCOUNT_ID/access/identity_providers" | jq -c '[.result[]? | .type]')" ;;
  protect) h=${2:?hostname}; emails=${3:?comma-separated emails}
           A="/accounts/$ACCOUNT_ID/access"
           # 1. login method: one-time PIN by email
           api GET "$A/identity_providers" | jq -e '.result[]? | select(.type=="onetimepin")' >/dev/null \
             || echo "idp onetimepin: $(api POST "$A/identity_providers" -d '{"name":"One-time PIN","type":"onetimepin","config":{}}' | ok)"
           # 2. service token for agents (secret is only returned once: saved to .creds)
           SVC="$ROOT/.creds/.env.cf-access.camunda-agent"
           if [ ! -f "$SVC" ]; then
             r=$(api POST "$A/service_tokens" -d '{"name":"camunda-agent","duration":"8760h"}')
             echo "service token: $(echo "$r" | ok)"
             [ "$(echo "$r" | jq -r .success)" = true ] || { echo "cannot create service token: the API token needs Access edit permissions"; exit 1; }
             ( umask 077; echo "$r" | jq -r '"# Cloudflare Access service token camunda-agent. Send headers CF-Access-Client-Id / CF-Access-Client-Secret.\nCF_ACCESS_TOKEN_ID=\(.result.id)\nCF_ACCESS_CLIENT_ID=\(.result.client_id)\nCF_ACCESS_CLIENT_SECRET=\(.result.client_secret)"' > "$SVC" )
           fi
           tid=$(grep '^CF_ACCESS_TOKEN_ID=' "$SVC" | cut -d= -f2)
           # 3. the app with two inline policies
           body=$(jq -n --arg h "$h" --arg e "$emails" --arg t "$tid" '{
             name: $h, domain: $h, type: "self_hosted", session_duration: "168h",
             app_launcher_visible: false, auto_redirect_to_identity: true,
             policies: [
               {name: "owners (email OTP)", decision: "allow", precedence: 1,
                include: ($e | split(",") | map({email: {email: .}}))},
               {name: "agents (service token)", decision: "non_identity", precedence: 2,
                include: [{service_token: {token_id: $t}}]}
             ]}')
           aid=$(api GET "$A/apps" | jq -r --arg h "$h" '.result[]? | select(.domain==$h) | .id' | head -1)
           if [ -n "$aid" ]; then echo "app $h: $(api PUT "$A/apps/$aid" -d "$body" | ok)"; else echo "app $h: $(api POST "$A/apps" -d "$body" | ok)"; fi ;;
  unprotect) h=${2:?hostname}
           aid=$(api GET "/accounts/$ACCOUNT_ID/access/apps" | jq -r --arg h "$h" '.result[]? | select(.domain==$h) | .id' | head -1)
           [ -n "$aid" ] && echo "delete app $h: $(api DELETE "/accounts/$ACCOUNT_ID/access/apps/$aid" | ok)" ;;
  *)       sed -n '2,17p' "$0"; exit 1 ;;
esac
