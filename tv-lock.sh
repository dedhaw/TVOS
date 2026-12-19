#!/usr/bin/env bash
# TV claim/release over SageOx murmurs, so agents never drive the one TV at the same time.
#
#   ./tv-lock.sh claim "what you are doing"   announce you are using the TV (critical murmur)
#   ./tv-lock.sh release ["summary"]          announce you are done with the TV
#   ./tv-lock.sh check                        exit 1 if another agent holds a live claim;
#                                              if nobody does, claim it for you
#   ./tv-lock.sh status                       print who holds the TV, if anyone
#
# Identity: $SAGEOX_AGENT_ID (set by `ox agent prime`), else $TV_AGENT, else $USER.
# A claim expires $TV_CLAIM_TTL_MIN minutes (default 30) after it was posted; re-claim to extend.
# TV_FORCE=1 skips the check (only when the user says to take over the TV).
# Without the ox CLI this script warns and lets the command through.
set -euo pipefail

TOPIC=tv
TTL_MIN="${TV_CLAIM_TTL_MIN:-30}"
ME="${SAGEOX_AGENT_ID:-${TV_AGENT:-${USER:-unknown}}}"
cmd="${1:-status}"
note="${2:-}"

if ! command -v ox >/dev/null 2>&1; then
  echo "tv-lock: ox CLI not found; skipping TV claim ($cmd)" >&2
  exit 0
fi

murmur() { # importance content — retries through ox's 1-murmur-per-5s rate limit
  local i
  for i in 1 2 3 4; do
    if ox murmur --topic="$TOPIC" --importance="$1" --agent-id="$ME" "$2" </dev/null >/dev/null 2>&1; then
      return 0
    fi
    sleep 3
  done
  echo "tv-lock: error: could not publish murmur: $2" >&2
  return 1
}

# Prints "holder<TAB>age_min<TAB>content" for the latest live claim, or nothing if the TV is free.
holder() {
  ox murmur list "$TOPIC" --since="${TTL_MIN}m" --limit=0 --json </dev/null 2>/dev/null \
    | python3 -I -c '
import json, sys, datetime
try:
    ms = json.load(sys.stdin).get("murmurs") or []
except Exception:
    sys.exit(0)
ms.sort(key=lambda m: m.get("timestamp", ""))
if not ms:
    sys.exit(0)
last = ms[-1]
content = last.get("content", "")
if not content.startswith("TV CLAIMED"):
    sys.exit(0)
ts = datetime.datetime.strptime(last["timestamp"][:19], "%Y-%m-%dT%H:%M:%S").replace(tzinfo=datetime.timezone.utc)
age = (datetime.datetime.now(datetime.timezone.utc) - ts).total_seconds() / 60
print("%s\t%d\t%s" % (last.get("agent_id") or "?", age, content))
' || true
}

case "$cmd" in
  claim)
    murmur critical "TV CLAIMED by $ME: ${note:-using the TV} — hold all ADB/make TV commands until 'TV RELEASED by $ME'."
    echo "tv-lock: claimed the TV as $ME"
    ;;
  release)
    murmur normal "TV RELEASED by $ME${note:+: $note}"
    echo "tv-lock: released the TV ($ME)"
    ;;
  status)
    h="$(holder)"
    if [ -z "$h" ]; then echo "tv-lock: TV is free"; else
      IFS=$'\t' read -r who age content <<<"$h"
      echo "tv-lock: TV held by $who (${age}m ago): $content"
    fi
    ;;
  check)
    [ "${TV_FORCE:-}" = "1" ] && { echo "tv-lock: TV_FORCE=1, skipping claim check" >&2; exit 0; }
    h="$(holder)"
    if [ -n "$h" ]; then
      IFS=$'\t' read -r who age content <<<"$h"
      if [ "$who" != "$ME" ]; then
        echo "error: the TV is in use by $who (claimed ${age}m ago): $content" >&2
        echo "Wait for 'TV RELEASED' (ox murmur list tv), or ask the user; TV_FORCE=1 only on their say-so." >&2
        exit 1
      fi
      exit 0
    fi
    murmur critical "TV CLAIMED by $ME: ${TV_NOTE:-make ${MAKE_TARGET:-tv command}} — hold all ADB/make TV commands until 'TV RELEASED by $ME'."
    echo "tv-lock: TV was free; claimed it as $ME (run 'make tv-release' when done)"
    ;;
  *)
    echo "usage: $0 claim [note] | release [summary] | check | status" >&2
    exit 2
    ;;
esac
