#!/usr/bin/env bash
# Who opened the write-up (camunda-docs.leo6103.com and camunda-pitch.leo6103.com, same content).
#   scripts/docs-visits.sh            # nginx log: summary + the last 30 views (no IPs are logged)
#   scripts/docs-visits.sh 200        # nginx log: the last 200 views
#   scripts/docs-visits.sh cf [days]  # Cloudflare Web Analytics (beacon page loads), last 1-7 days
# Tag the links you send: https://camunda-docs.leo6103.com/?ref=camunda-ta  -> shows up as ref=camunda-ta.
set -euo pipefail
cd "$(dirname "$0")/.."

if [[ "${1:-}" == cf ]]; then
  set -a; . .creds/.env.cloudflare.leo6103; set +a
  # With a requestHost filter, windows longer than ~8 days come back empty (no error), so cap at 7.
  DAYS=${2:-7}; (( DAYS > 7 )) && { echo "(capped to 7 days; older data: the dashboard)"; DAYS=7; }
  SINCE=$(date -u -v-"${DAYS}"d +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -d "-${DAYS} days" +%Y-%m-%dT%H:%M:%SZ)
  q() { # $1 = dimensions to group by
    jq -n --arg a "$ACCOUNT_ID" --arg s "$SINCE" --arg d "$1" '{
      query: ("query($a:String!,$s:Time!){viewer{accounts(filter:{accountTag:$a}){rumPageloadEventsAdaptiveGroups(limit:50,filter:{datetime_geq:$s,requestHost_in:[\"camunda-docs.leo6103.com\",\"camunda-pitch.leo6103.com\"]},orderBy:[count_DESC]){count dimensions{" + $d + "}}}}}"),
      variables: {a: $a, s: $s}}' |
    curl -s -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
      https://api.cloudflare.com/client/v4/graphql -d @- |
    jq -r '.errors // empty, (.data.viewer.accounts[0].rumPageloadEventsAdaptiveGroups[] | [.count, (.dimensions | to_entries | map(.value | tostring | if . == "" then "-" else . end) | join("  "))] | @tsv)'
  }
  echo "Cloudflare Web Analytics, camunda-docs + camunda-pitch since $SINCE"
  echo; echo "by host:"; q requestHost
  echo; echo "by country:"; q countryName
  echo; echo "by referer:"; q refererHost
  echo; echo "by device / browser:"; q "deviceType userAgentBrowser"
  exit 0
fi

N=${1:-30}
F=$(mktemp)
ssh leo-hetzner-vps-01 'docker exec camunda-docs cat /var/log/visits/visits.log 2>/dev/null' | jq -c 'select(.status==200)' > "$F" || true
echo "page views: $(wc -l < "$F")"
echo; echo "by host:"; jq -r '.host // "camunda-docs.leo6103.com"' "$F" | sort | uniq -c | sort -rn
echo; echo "by ref (shared link tag):"; jq -r '.ref' "$F" | sed 's/^$/(none)/' | sort | uniq -c | sort -rn
echo; echo "by country:"; jq -r '.country' "$F" | sed 's/^$/(unknown)/' | sort | uniq -c | sort -rn
echo; echo "by referer:"; jq -r '.referer' "$F" | sed -E 's#^(https?://[^/]+).*#\1#; s/^$/(direct)/' | sort | uniq -c | sort -rn | head
echo; echo "last $N:"; tail -n "$N" "$F" | jq -r '[.time[0:19], .country, (if .ref == "" then "-" else .ref end), .path, .ua[0:70]] | @tsv'
rm -f "$F"
