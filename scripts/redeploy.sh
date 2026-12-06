#!/usr/bin/env bash
# Rebuild and restart one of our own services on the VPS, default leo-idp-hub (no other container is touched).
#   scripts/redeploy.sh [leo-idp-hub|leo-idp-connector]
set -euo pipefail
SVC=${1:-leo-idp-hub}
cd /Users/leo/Projects/lab/resume/camunda-handson
rsync -az --delete --exclude node_modules/ --exclude dist/ --exclude target/ services/$SVC/ leo-hetzner-vps-01:/opt/camunda/services/$SVC/
ssh leo-hetzner-vps-01 "cd /opt/camunda && docker compose -f docker-compose.vps.yaml up -d --build $SVC 2>&1 | tail -3"
for i in $(seq 1 40); do
  s=$(ssh leo-hetzner-vps-01 "docker inspect -f '{{.State.Health.Status}}' $SVC" 2>/dev/null || true)
  [ "$s" = healthy ] && { echo "$SVC healthy"; exit 0; }; sleep 5
done; echo "not healthy"; exit 1
