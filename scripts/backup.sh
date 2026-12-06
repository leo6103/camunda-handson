#!/usr/bin/env bash
# Copy the data that took work to make from the VPS to this machine: backups/<UTC time>/ (gitignored: the Keycloak
# dump holds password hashes and client secrets).
#   leoidphub.dump  leo-idp-hub: projects, documents, test cases, runs, versions, processes
#   hub-db.dump     Camunda Hub: workspaces, projects, files, IDP projects, template versions
#   keycloak.dump   Keycloak: users (leo), clients and their secrets
#   docs-visits.log camunda-docs page views
#
#   scripts/backup.sh
#
# Restore one database (stop the app that uses it first), e.g. leo-idp-hub:
#   ssh leo-hetzner-vps-01 'docker exec -i leo-idp-hub-db pg_restore -U leoidphub -d leoidphub --clean --if-exists' < backups/<time>/leoidphub.dump
# The leo-idp-hub demo can also be rebuilt from files in the repo: node processes/invoice-intake/seed.mjs --reset
set -euo pipefail
cd "$(dirname "$0")/.."
OUT="backups/$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$OUT"
dump(){ # container user database
  ssh leo-hetzner-vps-01 "docker exec $1 pg_dump -U $2 -d $3 -Fc" > "$OUT/$4.dump"
  echo "  $4.dump  $(du -h "$OUT/$4.dump" | cut -f1)"
}
echo "backing up to $OUT"
dump leo-idp-hub-db leoidphub leoidphub leoidphub
dump hub-db hub-db-user hub-db hub-db
dump postgres keycloak keycloak keycloak
ssh leo-hetzner-vps-01 'docker exec camunda-docs cat /var/log/visits/visits.log 2>/dev/null' > "$OUT/docs-visits.log" || true
echo "  docs-visits.log  $(wc -l < "$OUT/docs-visits.log" | tr -d ' ') views"
chmod -R go-rwx "$OUT"
