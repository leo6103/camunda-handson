#!/usr/bin/env bash
# Who opened camunda-docs.leo6103.com: page views from the site's nginx log (no IPs are logged).
#   scripts/docs-visits.sh            # summary + the last 30 views
#   scripts/docs-visits.sh 200        # the last 200 views
# Tag the links you send: https://camunda-docs.leo6103.com/?ref=camunda-ta  -> shows up as ref=camunda-ta.
set -euo pipefail
N=${1:-30}
F=$(mktemp)
ssh leo-hetzner-vps-01 'docker exec camunda-docs cat /var/log/visits/visits.log 2>/dev/null' | jq -c 'select(.status==200)' > "$F" || true
echo "page views: $(wc -l < "$F")"
echo; echo "by ref (shared link tag):"; jq -r '.ref' "$F" | sed 's/^$/(none)/' | sort | uniq -c | sort -rn
echo; echo "by country:"; jq -r '.country' "$F" | sed 's/^$/(unknown)/' | sort | uniq -c | sort -rn
echo; echo "by referer:"; jq -r '.referer' "$F" | sed -E 's#^(https?://[^/]+).*#\1#; s/^$/(direct)/' | sort | uniq -c | sort -rn | head
echo; echo "last $N:"; tail -n "$N" "$F" | jq -r '[.time[0:19], .country, (if .ref == "" then "-" else .ref end), .path, .ua[0:70]] | @tsv'
rm -f "$F"
