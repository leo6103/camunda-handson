#!/usr/bin/env bash
# Save our commits on top of each pinned upstream ref as patch files in patches/<name>/,
# so the changes are tracked in this repo even though upstream/ is gitignored.
#
#   scripts/export-patches.sh            # all repos
#   scripts/export-patches.sh camunda    # one repo
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

grep -vE '^\s*(#|$)' "$ROOT/scripts/upstream.lock" | while read -r name url ref; do
  [ $# -gt 0 ] && [[ " $* " != *" $name "* ]] && continue
  dir="$ROOT/upstream/$name"
  [ -d "$dir/.git" ] || { echo "skip $name (not cloned)"; continue; }
  base=$(git -C "$dir" rev-parse -q --verify "refs/tags/$ref" || git -C "$dir" rev-parse "origin/$ref")
  out="$ROOT/patches/$name"
  rm -rf "$out"; mkdir -p "$out"
  n=$(git -C "$dir" rev-list --count "$base..HEAD")
  [ "$n" -gt 0 ] && git -C "$dir" format-patch -q -o "$out" "$base..HEAD"
  [ "$n" -eq 0 ] && rmdir "$out"
  echo "$name: $n patch(es)"
done
