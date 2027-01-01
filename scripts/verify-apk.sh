#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -lt 1 ]; then
    echo "usage: $0 <apk> [more-apks...]" >&2
    exit 2
fi

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [ -z "$SDK_ROOT" ]; then
    echo "ANDROID_SDK_ROOT/ANDROID_HOME is not set" >&2
    exit 2
fi

AAPT="$(find "$SDK_ROOT/build-tools" -maxdepth 2 -type f -name aapt 2>/dev/null | sort -V | tail -n 1)"
if [ -z "$AAPT" ]; then
    echo "aapt not found in $SDK_ROOT/build-tools" >&2
    exit 2
fi

for apk in "$@"; do
    if [ ! -f "$apk" ]; then
        echo "APK not found: $apk" >&2
        exit 1
    fi
    echo "Verifying $apk"
    PERMISSIONS="$("$AAPT" dump permissions "$apk")"
    echo "$PERMISSIONS"
    if echo "$PERMISSIONS" | grep -q "uses-permission"; then
        echo "ERROR: $apk declares Android permissions; Rarmob must remain permission-free" >&2
        exit 1
    fi
    if ! unzip -l "$apk" | grep -q "lib/"; then
        echo "ERROR: $apk does not contain native libraries" >&2
        exit 1
    fi
    SIZE="$("$AAPT" dump badging "$apk" | grep -m1 '^package:' | sed -E 's/.*versionName=.([^'"'"']*).*/\1/')"
    echo "Package OK (versionName=$SIZE, size=$(du -k "$apk" | cut -f1) KiB, zero permissions)"
done
