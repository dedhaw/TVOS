#!/usr/bin/env bash
# Reverses debloat.sh on Fire OS 7:
# - Re-enables every package listed in debloat-list.txt for user 0
# - Resets appops and netpolicy background restrictions on Amazon protected packages
# - Restores Fire TV stock screensaver and 1.0 animation scales
# - Resets PersonalDNSFilter additionalHosts.txt to a minimal header without force-stopping VPN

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

LIST_FILE="debloat-list.txt"
if [ ! -f "$LIST_FILE" ]; then
    echo "error: $LIST_FILE not found" >&2
    exit 1
fi

PKG_RE='^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$'
PACKAGES=()
while IFS= read -r raw_line || [ -n "$raw_line" ]; do
    line="${raw_line%$'\r'}"
    line="${line%%#*}"
    line="${line#"${line%%[![:space:]]*}"}"
    line="${line%"${line##*[![:space:]]}"}"
    [ -n "$line" ] || continue

    if ! [[ "$line" =~ $PKG_RE ]]; then
        echo "error: invalid package name in $LIST_FILE: '$line'" >&2
        exit 1
    fi
    PACKAGES+=("$line")
done < "$LIST_FILE"

INSTALLED_ALL="$(adb_cmd shell pm list packages --user 0 | tr -d '\r' | sed 's/^package://')"

echo "Re-enabling packages from $LIST_FILE ..."
for p in "${PACKAGES[@]}"; do
    if ! printf '%s\n' "$INSTALLED_ALL" | grep -qxF "$p"; then
        continue
    fi
    adb_cmd shell pm enable "$p" >/dev/null 2>&1 || adb_cmd shell cmd package install-existing "$p" >/dev/null 2>&1 || true
    echo "  enabled: $p"
done

echo "Resetting appops and netpolicy restrictions on Amazon protected packages ..."
PROTECTED_PKGS=(
    "com.amazon.tv.launcher"
    "com.amazon.firehomestarter"
    "com.amazon.device.metrics"
    "com.amazon.device.logmanager"
    "com.amazon.device.crashmanager"
    "com.amazon.ftvads.deeplinking"
    "com.fireos.usagestats.proxy"
)
# Also clear restrictions on any debloat-list package that may have been refused/restricted
RESTORE_RESTRICT_PKGS=("${PROTECTED_PKGS[@]}" "${PACKAGES[@]}")
SEEN_RESTORE=""
for p in "${RESTORE_RESTRICT_PKGS[@]}"; do
    if printf '%s\n' "$SEEN_RESTORE" | grep -qxF "$p"; then
        continue
    fi
    SEEN_RESTORE="${SEEN_RESTORE}${p}"$'\n'
    if ! printf '%s\n' "$INSTALLED_ALL" | grep -qxF "$p"; then
        continue
    fi
    adb_cmd shell cmd appops set "$p" RUN_IN_BACKGROUND allow >/dev/null 2>&1 || true
    adb_cmd shell cmd appops set "$p" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
    uid="$(adb_cmd shell dumpsys package "$p" 2>/dev/null | tr -d '\r' | sed -n 's/.*userId=\([0-9][0-9]*\).*/\1/p' | head -n 1)"
    if [ -n "$uid" ] && [ "$uid" -ge 10000 ] 2>/dev/null; then
        adb_cmd shell cmd netpolicy remove restrict-background-blacklist "$uid" >/dev/null 2>&1 || true
    fi
done

echo "Restoring Fire OS screensaver and animation scales ..."
adb_cmd shell settings put secure screensaver_components com.amazon.ftv.screensaver/.app.services.ScreensaverService
adb_cmd shell settings put secure screensaver_enabled 1
echo "Restoring Fire OS volume bar ..."
adb_cmd shell settings put global systemui_volume_controller 1
adb_cmd shell settings put global window_animation_scale 1.0
adb_cmd shell settings put global transition_animation_scale 1.0
adb_cmd shell settings put global animator_duration_scale 1.0

if printf '%s\n' "$INSTALLED_ALL" | grep -qxF "dnsfilter.android"; then
    HOST_DIR="/sdcard/Android/data/dnsfilter.android/files/PersonalDNSFilter"
    TMP_HOSTS="$(mktemp)"
    trap 'rm -f "$TMP_HOSTS"' EXIT
    cat <<'EOF' > "$TMP_HOSTS"
# PersonalDNSFilter additionalHosts.txt (restored to empty by restore.sh)
EOF
    adb_cmd shell mkdir -p "$HOST_DIR"
    adb_cmd push "$TMP_HOSTS" "$HOST_DIR/additionalHosts.txt"
    echo "Restored empty $HOST_DIR/additionalHosts.txt (reboot TV to apply without disrupting VPN)."
fi

echo "Restored. Optional: adb uninstall com.halo.tvhome"
