#!/usr/bin/env bash
# Ship this project to the VPS and bring the stack up.
#
#   ./deploy/deploy.sh                      # deploy to the default host
#   HOST=other-host ./deploy/deploy.sh      # somewhere else
#
# Needs an ssh-agent holding the host key:  ssh-add ~/.ssh/leo-hetzner-vps-01
set -euo pipefail

HOST="${HOST:-leo-hetzner-vps-01}"
REMOTE_DIR="${REMOTE_DIR:-/opt/camunda-lab}"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

[[ -f "$HERE/deploy/.env.vps" ]] || { echo "missing deploy/.env.vps (secrets)"; exit 1; }

echo "==> checking $HOST"
ssh -o BatchMode=yes "$HOST" 'command -v docker >/dev/null || { echo "docker missing on the host"; exit 1; }
  docker compose version >/dev/null || { echo "docker compose v2 missing on the host"; exit 1; }'

echo "==> syncing source to $HOST:$REMOTE_DIR"
ssh -o BatchMode=yes "$HOST" "mkdir -p $REMOTE_DIR"
rsync -az --delete \
  --exclude node_modules --exclude state --exclude '.env.vps' \
  "$HERE/" "$HOST:$REMOTE_DIR/app/"

# The secrets file goes over separately and never lands in the synced tree.
scp -q "$HERE/deploy/.env.vps" "$HOST:$REMOTE_DIR/app/deploy/.env"
ssh -o BatchMode=yes "$HOST" "chmod 600 $REMOTE_DIR/app/deploy/.env"

echo "==> building and starting"
ssh -o BatchMode=yes "$HOST" "cd $REMOTE_DIR/app/deploy && docker compose up -d --build"

echo "==> waiting for camunda to report healthy (first boot takes a couple of minutes)"
ssh -o BatchMode=yes "$HOST" "cd $REMOTE_DIR/app/deploy && for i in \$(seq 1 40); do
    s=\$(docker compose ps --format '{{.Service}} {{.Health}}' | awk '\$1==\"camunda\"{print \$2}')
    [ \"\$s\" = healthy ] && { echo 'camunda healthy'; break; }
    sleep 15
  done; docker compose ps"

echo "==> deploying the BPMN into the cluster"
ssh -o BatchMode=yes "$HOST" "cd $REMOTE_DIR/app/deploy && docker compose run --rm --no-deps \
  -e CAMUNDA_REST_URL=http://camunda:8080/v2 workers node src/deploy-bpmn.js"

echo
echo "done. Operate: https://camunda.leo6103.com/operate"
echo "logs:  ssh $HOST 'cd $REMOTE_DIR/app/deploy && docker compose logs -f workers'"
