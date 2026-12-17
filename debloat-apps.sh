#!/usr/bin/env bash
# Uninstalls unwanted pre-installed / third-party streaming & utility apps for user 0
# while guarding Halo Home, personalDNSfilter, AirPlay, remote pairing, and Fire OS core packages.

set -euo pipefail
export LC_ALL=C

cd "$(dirname "$0")"

load_tv_env() {
    local env_file=".tv.env"
    [ -f "$env_file" ] || return 0
    local line key val
    while IFS= read -r line || [ -n "$line" ]; do
        line="${line%$'\r'}"
        case "$line" in
            ''|'#'*) continue ;;
        esac
        [[ "$line" == *=* ]] || continue
        key="${line%%=*}"
        val="${line#*=}"
        key="${key#"${key%%[![:space:]]*}"}"
        key="${key%"${key##*[![:space:]]}"}"
        val="${val#"${val%%[![:space:]]*}"}"
        val="${val%"${val##*[![:space:]]}"}"
        case "$val" in
            \"*\") val="${val#\"}"; val="${val%\"}" ;;
            \'*\') val="${val#\'}"; val="${val%\'}" ;;
        esac
        if [ "$key" = "TV_IP" ] && [ -z "${TV_IP:-}" ]; then
            TV_IP="$val"
        elif [ "$key" = "ADB_SERIAL" ] && [ -z "${ADB_SERIAL:-}" ]; then
            ADB_SERIAL="$val"
        fi
    done < "$env_file"
}

adb_cmd() {
    if [ -n "${ADB_SERIAL:-}" ]; then
        adb -s "$ADB_SERIAL" "$@"
    elif [ -n "${ANDROID_SERIAL:-}" ]; then
        adb -s "$ANDROID_SERIAL" "$@"
    elif [ -n "${TV_IP:-}" ]; then
        adb -s "${TV_IP}:5555" "$@"
    else
        adb "$@"
    fi
}

PKG_RE='^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$'
CORE_GUARD_RE='^(android|android\.ext\..*|com\.android\.systemui|com\.android\.settings|com\.android\.packageinstaller|com\.android\.shell|com\.android\.providers\..*|com\.android\.location\.fused|com\.android\.bluetooth|com\.android\.vpndialogs|com\.amazon\.vizzini|com\.amazon\.tv\.launcher|com\.amazon\.firehomestarter|com\.amazon\.tv\.settings\..*|com\.amazon\.tv\.quicksettings|com\.amazon\.tv\.ime|com\.amazon\.fireinputdevices|com\.amazon\.device\.bluetooth.*|com\.amazon\.autopairservice|com\.amazon\.tv\.devicecontrol.*|com\.amazon\.franktvinput|com\.mediatek\.tvinput.*|com\.mediatek\.tv\.agent|com\.amazon\.tv\.inputpreference\.service|com\.amazon\.tv\.livetv|com\.amazon\.mediatek\.livetv|com\.amazon\.tv\.channelscan|com\.amazon\.webview\.chromium|com\.amazon\.connectivitycontroller|com\.amazon\.device\.settings|com\.amazon\.dcp|com\.amazon\.imp|com\.amazon\.identity\.auth\.device\.authorization|com\.amazon\.tv\.oobe.*|com\.apple\.airplay\.amazon\.airplay|com\.amazon\.airplaydaemon|com\.amazon\.dialservice|com\.amazon\.whisperlink\..*|com\.amazon\.whisperplay\..*|com\.halo\.tvhome|dnsfilter\.android)$'

PACKAGES=(
    "com.netflix.ninja"
    "com.disney.disneyplus"
    "com.amazon.firetv.youtube"
    "com.amazon.firetv.youtube.tv"
    "com.spotify.tv.android"
    "com.crunchyroll.crunchyroid"
    "com.hbo.hbonow"
    "com.hulu.plus"
    "com.peacock.peacockfiretv"
    "com.sling"
    "com.tubitv.ott"
    "com.univision.prendetv"
    "tv.pluto.android"
    "tv.twitch.android.viewer"
    "com.ionitech.airscreen"
    "org.mozilla.tv.firefox"
    "com.esaba.downloader"
    "com.aftvnews.loader.screensaversettings"
)

for p in "${PACKAGES[@]}"; do
    if ! [[ "$p" =~ $PKG_RE ]]; then
        echo "error: invalid package name: '$p'" >&2
        exit 1
    fi
    if [[ "$p" =~ $CORE_GUARD_RE ]]; then
        echo "error: refused to proceed; critical package matched CORE_GUARD_RE: '$p'" >&2
        exit 1
    fi
done

load_tv_env

state="$(adb_cmd get-state 2>/dev/null || true)"
if [ "$state" != "device" ] && [ -n "${TV_IP:-}" ]; then
    adb connect "${TV_IP}:5555" >/dev/null 2>&1 || true
    state="$(adb_cmd get-state 2>/dev/null || true)"
fi
if [ "$state" != "device" ]; then
    echo "error: no ADB device ready (state: ${state:-none}). Connect a TV or set TV_IP/ADB_SERIAL in .tv.env" >&2
    exit 1
fi

INSTALLED_ALL="$(adb_cmd shell pm list packages --user 0 | tr -d '\r' | sed 's/^package://')"

UNINSTALLED_COUNT=0
SKIPPED_ABSENT=0
FAILED_COUNT=0

echo "Uninstalling third-party bloat packages..."
for p in "${PACKAGES[@]}"; do
    if ! printf '%s\n' "$INSTALLED_ALL" | grep -qxF "$p"; then
        echo "  not installed: $p"
        SKIPPED_ABSENT=$((SKIPPED_ABSENT + 1))
        continue
    fi
    if out="$(adb_cmd uninstall "$p" 2>&1)" && printf '%s' "$out" | grep -qi "Success"; then
        echo "  uninstalled: $p"
        UNINSTALLED_COUNT=$((UNINSTALLED_COUNT + 1))
    else
        echo "  failed: $p (${out//$'\r'/})"
        FAILED_COUNT=$((FAILED_COUNT + 1))
    fi
done

echo "Summary: uninstalled=$UNINSTALLED_COUNT, not_installed=$SKIPPED_ABSENT, failed=$FAILED_COUNT"
echo ""
echo "Remaining third-party packages:"
adb_cmd shell pm list packages -3 | tr -d '\r' | sort
