#!/usr/bin/env bash
set -euo pipefail

# launchd runs with a minimal PATH; include Homebrew, Docker/Colima, and system locations.
export PATH="/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin:${PATH:-}"

REPO_DIR="${VOICECOACH_REPO_DIR:-$HOME/projects/voicecoach}"
BRANCH="${VOICECOACH_BRANCH:-main}"
LOCK_DIR="${VOICECOACH_LOCK_DIR:-/tmp/voicecoach-autodeploy.lock}"
DOCKER_BIN="${VOICECOACH_DOCKER_BIN:-docker}"

log() {
  printf '[%s] [voicecoach-autodeploy] %s\n' "$(date -u '+%Y-%m-%dT%H:%M:%SZ')" "$*"
}

if [[ ! -d "$REPO_DIR" ]]; then
  log "Repo directory not found ($REPO_DIR); skipping."
  exit 0
fi

if [[ ! -e "$REPO_DIR/.git" ]] || ! git -C "$REPO_DIR" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  log "Directory is not a git repository ($REPO_DIR); skipping."
  exit 0
fi

if [[ -z "${BRANCH// /}" || "$BRANCH" == -* || "$BRANCH" == +* || "$BRANCH" == *:* || "$BRANCH" =~ [[:space:]] ]] \
  || ! git -C "$REPO_DIR" check-ref-format --branch "$BRANCH" >/dev/null 2>&1; then
  log "Invalid VOICECOACH_BRANCH ($BRANCH); skipping."
  exit 0
fi

if ! "$DOCKER_BIN" info >/dev/null 2>&1; then
  log "Docker daemon is not ready yet; skipping."
  exit 0
fi

# Normalize LOCK_DIR to an absolute path before cd "$REPO_DIR" so the EXIT trap
# always removes the exact directory created.
case "$LOCK_DIR" in
  /*) ;;
  *) LOCK_DIR="$PWD/$LOCK_DIR" ;;
esac

# Atomic non-blocking lock; register cleanup trap only after acquiring ownership
# so concurrent ticks that exit early never remove another tick's lock.
if ! mkdir "$LOCK_DIR" 2>/dev/null; then
  exit 0
fi
trap 'rmdir "$LOCK_DIR" 2>/dev/null || true' EXIT

cd "$REPO_DIR"

git fetch origin "$BRANCH" --quiet

LOCAL_SHA="$(git rev-parse HEAD)"
REMOTE_SHA="$(git rev-parse "origin/$BRANCH")"

if [[ "$LOCAL_SHA" == "$REMOTE_SHA" ]]; then
  exit 0
fi

log "Update detected on origin/$BRANCH: ${LOCAL_SHA} -> ${REMOTE_SHA}. Pulling and redeploying..."

git pull --ff-only origin "$BRANCH"

# Stamp the actual checked-out HEAD in case origin/$BRANCH advanced between fetch and pull.
DEPLOY_SHA="$(git rev-parse HEAD)"
export VOICECOACH_GIT_SHA="$DEPLOY_SHA"

"$DOCKER_BIN" compose up -d --build --force-recreate

log "Deploy complete for VOICECOACH_GIT_SHA=${DEPLOY_SHA}."
