#!/usr/bin/env bash
# Clone (or update) every upstream repo listed in scripts/upstream.lock into upstream/<name>,
# checked out at the pinned ref, on a local working branch leo/<ref> where our changes live.
#
#   scripts/fetch-upstream.sh            # all repos
#   scripts/fetch-upstream.sh camunda    # one repo
#
# Clones are blobless (--filter=blob:none): full history, but file contents are fetched lazily,
# so camunda/camunda costs a few hundred MB instead of ~2 GB.
# upstream/ is gitignored. Our changes are kept as patch files in patches/<name>/ (scripts/export-patches.sh).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$ROOT/upstream"

grep -vE '^\s*(#|$)' "$ROOT/scripts/upstream.lock" | while read -r name url ref; do
  [ $# -gt 0 ] && [[ " $* " != *" $name "* ]] && continue
  dir="$ROOT/upstream/$name"
  if [ ! -d "$dir/.git" ]; then
    echo "==> cloning $name @ $ref"
    git clone --filter=blob:none --no-checkout "$url" "$dir"
  else
    echo "==> fetching $name"
    git -C "$dir" fetch --tags origin
  fi
  branch="leo/$ref"
  if git -C "$dir" rev-parse --verify -q "$branch" >/dev/null; then
    git -C "$dir" checkout -q "$branch"
  else
    git -C "$dir" checkout -q -b "$branch" "$( git -C "$dir" rev-parse -q --verify "refs/tags/$ref" >/dev/null && echo "refs/tags/$ref" || echo "origin/$ref" )"
  fi
  # Re-apply our patches on a fresh branch (skipped if they are already in history).
  if [ -d "$ROOT/patches/$name" ] && ls "$ROOT/patches/$name"/*.patch >/dev/null 2>&1; then
    git -C "$dir" am --3way "$ROOT/patches/$name"/*.patch 2>/dev/null || { git -C "$dir" am --abort 2>/dev/null || true; echo "   patches for $name already applied or need manual merge"; }
  fi
  echo "   $name: $(git -C "$dir" log -1 --format='%h %s' | cut -c1-80)"
done
