#!/usr/bin/env bash
# Deploy a deliberately broken variant next to the real process and drive one sample through it.
#   docs/issues/repro/repro.sh rpa docs/issues/repro/issue-003-before.robot run stark-INV-9001.pdf
#   docs/issues/repro/repro.sh idp - start vandelay-corrupt-scan.pdf
# The variants use their own ids (invoice-approval-repro-*, post-invoice-legacy-erp-repro), so the
# real process and script are never replaced.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../../.." && pwd)"; cd "$ROOT"
kind=$1 script=$2; shift 2
set -a; . .creds/.env.platform; set +a
export CAMUNDA_CLIENT_SECRET="$ORCHESTRATION_CLIENT_SECRET" RESULTS_FILE=docs/issues/repro/last-run.md
export PROCESS_ID="invoice-approval-repro-$kind" BPMN_FILE="docs/issues/repro/repro-$kind.bpmn" RPA_ID=post-invoice-legacy-erp-repro
[ "$script" != - ] && export RPA_SCRIPT="$script"
node processes/invoice-approval/run-demo.mjs deploy
node processes/invoice-approval/run-demo.mjs "$@"
