#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VERSIONS="$ROOT/native/versions.json"

read_field() {
    python3 - "$VERSIONS" "$1" <<'PY'
import json
import sys
with open(sys.argv[1], "r", encoding="utf-8") as handle:
    data = json.load(handle)
value = data
for key in sys.argv[2].split("."):
    value = value[key]
print(value)
PY
}

VERSION="$(read_field libarchive.version)"
URL="$(read_field libarchive.url)"
SHA256="$(read_field libarchive.sha256)"
DEST="$ROOT/native/third_party/libarchive-$VERSION"

if [ -f "$DEST/CMakeLists.txt" ]; then
    echo "libarchive $VERSION already present at $DEST"
    exit 0
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

ARCHIVE_FILE="$TMP_DIR/libarchive-$VERSION.tar.xz"
echo "Downloading libarchive $VERSION"
curl -fsSL --retry 3 "$URL" -o "$ARCHIVE_FILE"
printf '%s  %s\n' "$SHA256" "$ARCHIVE_FILE" | sha256sum -c -

mkdir -p "$ROOT/native/third_party"
tar -xJf "$ARCHIVE_FILE" -C "$ROOT/native/third_party"
test -f "$DEST/CMakeLists.txt"
echo "libarchive $VERSION ready at $DEST"
