#!/usr/bin/env bash
set -euo pipefail
# Bash 5.2+ defaults patsub_replacement on, which expands `&` in `${s//</&lt;}` to the matched char.
shopt -u patsub_replacement 2>/dev/null || true

LABEL="${VOICECOACH_LAUNCHD_LABEL:-com.voicecoach.autodeploy}"
REPO_DIR="${VOICECOACH_REPO_DIR:-$HOME/projects/voicecoach}"
PLIST_PATH="${VOICECOACH_PLIST_PATH:-$HOME/Library/LaunchAgents/${LABEL}.plist}"
LOG_PATH="${VOICECOACH_LOG_PATH:-$HOME/Library/Logs/voicecoach-autodeploy.log}"
LAUNCHCTL="${VOICECOACH_LAUNCHCTL:-launchctl}"
DOMAIN_TARGET="gui/$(id -u)"
LAUNCHD_PATH="/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"

xml_escape() {
  local s="$1"
  s="${s//&/&amp;}"
  s="${s//</&lt;}"
  s="${s//>/&gt;}"
  s="${s//\"/&quot;}"
  s="${s//\'/&apos;}"
  printf '%s' "$s"
}

if [[ $# -gt 1 ]]; then
  printf 'Usage: %s [--uninstall]\n' "$0" >&2
  exit 1
fi

MODE="install"
if [[ $# -eq 1 ]]; then
  case "$1" in
    --uninstall)
      MODE="uninstall"
      ;;
    --help|-h)
      printf 'Usage: %s [--uninstall]\n' "$0"
      exit 0
      ;;
    *)
      printf 'Unknown argument: %s\nUsage: %s [--uninstall]\n' "$1" "$0" >&2
      exit 1
      ;;
  esac
fi

if [[ "$MODE" == "uninstall" ]]; then
  "$LAUNCHCTL" bootout "$DOMAIN_TARGET" "$PLIST_PATH" 2>/dev/null || true
  rm -f "$PLIST_PATH"
  printf 'Uninstalled LaunchAgent %s (%s)\n' "$LABEL" "$PLIST_PATH"
  exit 0
fi

DEPLOY_SCRIPT="$REPO_DIR/scripts/mac-auto-deploy.sh"
if [[ ! -x "$DEPLOY_SCRIPT" ]]; then
  printf 'Error: %s does not exist or is not executable.\n' "$DEPLOY_SCRIPT" >&2
  exit 1
fi

mkdir -p "$(dirname "$PLIST_PATH")" "$(dirname "$LOG_PATH")"

ESC_LABEL="$(xml_escape "$LABEL")"
ESC_DEPLOY_SCRIPT="$(xml_escape "$DEPLOY_SCRIPT")"
ESC_REPO_DIR="$(xml_escape "$REPO_DIR")"
ESC_LOG_PATH="$(xml_escape "$LOG_PATH")"
ESC_PATH="$(xml_escape "$LAUNCHD_PATH")"

TMP_PLIST="$(mktemp "$(dirname "$PLIST_PATH")/.${LABEL}.XXXXXX")"
trap 'rm -f "$TMP_PLIST"' EXIT

cat >"$TMP_PLIST" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key>
  <string>${ESC_LABEL}</string>
  <key>ProgramArguments</key>
  <array>
    <string>/bin/bash</string>
    <string>${ESC_DEPLOY_SCRIPT}</string>
  </array>
  <key>WorkingDirectory</key>
  <string>${ESC_REPO_DIR}</string>
  <key>RunAtLoad</key>
  <true/>
  <key>StartInterval</key>
  <integer>60</integer>
  <key>StandardOutPath</key>
  <string>${ESC_LOG_PATH}</string>
  <key>StandardErrorPath</key>
  <string>${ESC_LOG_PATH}</string>
  <key>EnvironmentVariables</key>
  <dict>
    <key>PATH</key>
    <string>${ESC_PATH}</string>
    <key>VOICECOACH_REPO_DIR</key>
    <string>${ESC_REPO_DIR}</string>
  </dict>
</dict>
</plist>
EOF

chmod 644 "$TMP_PLIST"
mv -f "$TMP_PLIST" "$PLIST_PATH"
trap - EXIT

"$LAUNCHCTL" bootout "$DOMAIN_TARGET" "$PLIST_PATH" 2>/dev/null || true
"$LAUNCHCTL" bootstrap "$DOMAIN_TARGET" "$PLIST_PATH"

printf 'Installed LaunchAgent %s at %s (logs: %s)\n' "$LABEL" "$PLIST_PATH" "$LOG_PATH"
