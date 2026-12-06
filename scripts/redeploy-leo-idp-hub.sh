#!/usr/bin/env bash
# Rebuild and restart only leo-idp-hub on the VPS (no other container is touched).
set -euo pipefail
cd /Users/leo/Projects/lab/resume/camunda-handson
rsync -az --delete --exclude node_modules/ --exclude dist/ --exclude target/ services/leo-idp-hub/ leo-hetzner-vps-01:/opt/camunda/services/leo-idp-hub/
ssh leo-hetzner-vps-01 'cd /opt/camunda && docker compose -f docker-compose.vps.yaml up -d --build leo-idp-hub 2>&1 | tail -3'
for i in $(seq 1 40); do
  s=$(ssh leo-hetzner-vps-01 "docker inspect -f '{{.State.Health.Status}}' leo-idp-hub" 2>/dev/null || true)
  [ "$s" = healthy ] && { echo "leo-idp-hub healthy"; exit 0; }; sleep 5
done; echo "not healthy"; exit 1
