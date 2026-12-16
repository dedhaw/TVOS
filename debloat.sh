#!/usr/bin/env bash
# Reversible Fire OS 7 debloat for Halo Home:
# - Backs up current package/settings/policy state under backup/<timestamp>/
# - Sets Halo Art Mode as the screensaver before disabling Fire TV screensaver
# - Removes legacy tv.dumbtv.home if still installed
# - Disables packages in debloat-list.txt for user 0 (guarded against critical pkgs)
# - Restricts background/network activity for Fire OS protected telemetry/launcher pkgs
# - Pushes dnsfilter-hosts.txt to PersonalDNSFilter without force-stopping its VPN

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
CORE_GUARD_RE='^(android|android\.ext\..*|com\.android\.systemui|com\.android\.settings|com\.android\.packageinstaller|com\.android\.shell|com\.android\.providers\..*|com\.android\.location\.fused|com\.android\.bluetooth|com\.android\.vpndialogs|com\.amazon\.vizzini|com\.amazon\.tv\.launcher|com\.amazon\.firehomestarter|com\.amazon\.tv\.settings\..*|com\.amazon\.tv\.quicksettings|com\.amazon\.tv\.ime|com\.amazon\.fireinputdevices|com\.amazon\.device\.bluetooth.*|com\.amazon\.autopairservice|com\.amazon\.tv\.devicecontrol.*|com\.amazon\.franktvinput|com\.mediatek\.tvinput.*|com\.mediatek\.tv\.agent|com\.amazon\.tv\.inputpreference\.service|com\.amazon\.tv\.livetv|com\.amazon\.mediatek\.livetv|com\.amazon\.tv\.channelscan|com\.amazon\.webview\.chromium|com\.amazon\.connectivitycontroller|com\.amazon\.device\.settings|com\.amazon\.dcp|com\.amazon\.imp|com\.amazon\.identity\.auth\.device\.authorization|com\.amazon\.tv\.oobe.*|com\.apple\.airplay\.amazon\.airplay|com\.amazon\.airplaydaemon|com\.amazon\.dialservice|com\.amazon\.whisperlink\..*|com\.amazon\.whisperplay\..*|com\.halo\.tvhome|dnsfilter\.android)$'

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
    if [[ "$line" =~ $CORE_GUARD_RE ]]; then
        echo "error: refused to proceed; critical package matched CORE_GUARD_RE: '$line'" >&2
        exit 1
    fi
    PACKAGES+=("$line")
done < "$LIST_FILE"

# Pre-change backup
BACKUP_DIR="backup/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$BACKUP_DIR"
echo "Saving pre-change backup to $BACKUP_DIR ..."
adb_cmd shell pm list packages -e --user 0 | tr -d '\r' > "$BACKUP_DIR/packages-enabled.txt"
adb_cmd shell pm list packages -d --user 0 | tr -d '\r' > "$BACKUP_DIR/packages-disabled.txt"
adb_cmd shell pm list packages -3 --user 0 | tr -d '\r' > "$BACKUP_DIR/packages-3p.txt"
adb_cmd shell getprop | tr -d '\r' > "$BACKUP_DIR/getprop.txt"
adb_cmd shell settings list system | tr -d '\r' > "$BACKUP_DIR/settings-system.txt"
adb_cmd shell settings list secure | tr -d '\r' > "$BACKUP_DIR/settings-secure.txt"
adb_cmd shell settings list global | tr -d '\r' > "$BACKUP_DIR/settings-global.txt"
adb_cmd shell dumpsys deviceidle whitelist | tr -d '\r' > "$BACKUP_DIR/deviceidle-whitelist.txt"
adb_cmd shell cmd netpolicy list restrict-background-blacklist | tr -d '\r' > "$BACKUP_DIR/netpolicy-blacklist.txt" 2>/dev/null || true

# Step 1: Switch screensaver to Halo Art Mode BEFORE disabling com.amazon.ftv.screensaver
echo "Step 1: Configuring Halo Art Mode screensaver & snappy transitions ..."
adb_cmd shell settings put secure screensaver_components com.halo.tvhome/.ArtModeDream
adb_cmd shell settings put secure screensaver_enabled 1
adb_cmd shell settings put global alarm_manager_constants min_futurity=0
adb_cmd shell settings put global window_animation_scale 0.5
adb_cmd shell settings put global transition_animation_scale 0.5

# Step 2: Remove legacy tv.dumbtv.home if installed
echo "Step 2: Checking for legacy tv.dumbtv.home ..."
INSTALLED_ALL="$(adb_cmd shell pm list packages --user 0 | tr -d '\r' | sed 's/^package://')"
if printf '%s\n' "$INSTALLED_ALL" | grep -qxF "tv.dumbtv.home"; then
    adb_cmd shell dumpsys deviceidle whitelist -tv.dumbtv.home >/dev/null 2>&1 || true
    adb_cmd uninstall tv.dumbtv.home
    echo "  uninstalled tv.dumbtv.home"
else
    echo "  tv.dumbtv.home not installed"
fi

# Step 3: Disable each installed & currently-enabled package in debloat-list.txt
echo "Step 3: Disabling packages from $LIST_FILE for user 0 ..."
ENABLED_BEFORE="$(adb_cmd shell pm list packages -e --user 0 | tr -d '\r' | sed 's/^package://')"
REFUSED=()
DISABLED_COUNT=0
SKIPPED_ABSENT=0
ALREADY_DISABLED=0

for p in "${PACKAGES[@]}"; do
    if ! printf '%s\n' "$INSTALLED_ALL" | grep -qxF "$p"; then
        SKIPPED_ABSENT=$((SKIPPED_ABSENT + 1))
        continue
    fi
    if ! printf '%s\n' "$ENABLED_BEFORE" | grep -qxF "$p"; then
        ALREADY_DISABLED=$((ALREADY_DISABLED + 1))
        continue
    fi
    if out="$(adb_cmd shell pm disable-user --user 0 "$p" 2>&1)" && printf '%s' "$out" | grep -qi "disabled" && ! printf '%s' "$out" | grep -qiE "exception|error|cannot disable"; then
        echo "  disabled: $p"
        DISABLED_COUNT=$((DISABLED_COUNT + 1))
    else
        echo "  refused (protected): $p (${out//$'\r'/})"
        REFUSED+=("$p")
    fi
done
echo "Summary: disabled=$DISABLED_COUNT, already_disabled=$ALREADY_DISABLED, not_installed=$SKIPPED_ABSENT, refused=${#REFUSED[@]}"

# Step 4: Verify enabled package list after disabling
echo "Step 4: Verifying post-debloat enabled packages ..."
ENABLED_AFTER="$(adb_cmd shell pm list packages -e --user 0 | tr -d '\r' | sed 's/^package://')"
STILL_ENABLED=()
for p in "${PACKAGES[@]}"; do
    if printf '%s\n' "$ENABLED_AFTER" | grep -qxF "$p"; then
        STILL_ENABLED+=("$p")
    fi
done
if [ "${#STILL_ENABLED[@]}" -gt 0 ]; then
    echo "Still enabled (protected by Fire OS): ${STILL_ENABLED[*]}"
else
    echo "All installed packages from $LIST_FILE are disabled."
fi

# Step 5: Restrict Fire OS protected packages (appops + netpolicy for UID >= 10000)
echo "Step 5: Applying background/network restrictions to protected Fire OS packages ..."
PROTECTED_PKGS=(
    "com.amazon.tv.launcher"
    "com.amazon.firehomestarter"
    "com.amazon.device.metrics"
    "com.amazon.device.logmanager"
    "com.amazon.device.crashmanager"
    "com.amazon.ftvads.deeplinking"
    "com.fireos.usagestats.proxy"
)
if [ "${#REFUSED[@]}" -gt 0 ]; then
    PROTECTED_PKGS+=("${REFUSED[@]}")
fi

SEEN_PROTECTED=""
for p in "${PROTECTED_PKGS[@]}"; do
    if printf '%s\n' "$SEEN_PROTECTED" | grep -qxF "$p"; then
        continue
    fi
    SEEN_PROTECTED="${SEEN_PROTECTED}${p}"$'\n'
    if ! printf '%s\n' "$INSTALLED_ALL" | grep -qxF "$p"; then
        continue
    fi
    adb_cmd shell cmd appops set "$p" RUN_IN_BACKGROUND ignore >/dev/null 2>&1 || true
    adb_cmd shell cmd appops set "$p" RUN_ANY_IN_BACKGROUND ignore >/dev/null 2>&1 || true
    uid="$(adb_cmd shell dumpsys package "$p" 2>/dev/null | tr -d '\r' | sed -n 's/.*userId=\([0-9][0-9]*\).*/\1/p' | head -n 1)"
    if [ -n "$uid" ] && [ "$uid" -ge 10000 ] 2>/dev/null; then
        adb_cmd shell cmd netpolicy add restrict-background-blacklist "$uid" >/dev/null 2>&1 || true
        echo "  restricted $p (uid=$uid)"
    else
        echo "  restricted appops only for $p (uid=${uid:-unknown} < 10000)"
    fi
done

# Optional harmless force-stop for non-launcher telemetry packages only
# (never force-stop com.amazon.tv.launcher while running or dnsfilter.android)
for p in com.amazon.device.metrics com.amazon.ftvads.deeplinking com.fireos.usagestats.proxy; do
    if printf '%s\n' "$INSTALLED_ALL" | grep -qxF "$p"; then
        adb_cmd shell am force-stop "$p" >/dev/null 2>&1 || true
    fi
done

# Step 6: Push personalDNSfilter hosts if dnsfilter.android is installed
echo "Step 6: Checking personalDNSfilter (dnsfilter.android) ..."
if printf '%s\n' "$INSTALLED_ALL" | grep -qxF "dnsfilter.android" && [ -f "dnsfilter-hosts.txt" ]; then
    HOST_DIR="/sdcard/Android/data/dnsfilter.android/files/PersonalDNSFilter"
    adb_cmd shell mkdir -p "$HOST_DIR"
    adb_cmd push "dnsfilter-hosts.txt" "$HOST_DIR/additionalHosts.txt"
    echo "Pushed dnsfilter-hosts.txt to $HOST_DIR/additionalHosts.txt."
    echo "NOTE: Reboot the TV when ready so PersonalDNSFilter activates the new additionalHosts.txt cleanly without disrupting its VPN."
else
    echo "  dnsfilter.android not installed or dnsfilter-hosts.txt missing; skipping hosts push."
fi

echo "Debloat complete."
