#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VERSIONS="$ROOT/native/versions.json"
DEST_ROOT="$ROOT/native/third_party"

mkdir -p "$DEST_ROOT"

python3 - "$VERSIONS" "$DEST_ROOT" <<'PY'
import hashlib
import json
import os
import shutil
import sys
import tarfile
import tempfile
import urllib.request

versions_path, dest_root = sys.argv[1], sys.argv[2]
with open(versions_path, "r", encoding="utf-8") as handle:
    versions = json.load(handle)

for key, info in versions.items():
    version = info["version"]
    dest = os.path.join(dest_root, f"{key}-{version}")
    if os.path.isfile(os.path.join(dest, "CMakeLists.txt")) or os.path.isdir(dest):
        print(f"{key} {version}: already present")
        continue

    url = info["url"]
    expected = info["sha256"].lower()
    print(f"{key} {version}: downloading {url}")
    with tempfile.TemporaryDirectory(dir=dest_root, prefix=f".{key}-") as tmp:
        archive_path = os.path.join(tmp, "source.tar")
        with urllib.request.urlopen(url, timeout=120) as response, open(archive_path, "wb") as out:
            shutil.copyfileobj(response, out)

        digest = hashlib.sha256()
        with open(archive_path, "rb") as handle:
            for chunk in iter(lambda: handle.read(1024 * 1024), b""):
                digest.update(chunk)
        actual = digest.hexdigest()
        if actual != expected:
            raise SystemExit(
                f"checksum mismatch for {key} {version}: expected {expected}, got {actual}"
            )

        extract_dir = os.path.join(tmp, "extract")
        os.makedirs(extract_dir)
        with tarfile.open(archive_path, "r:*") as archive:
            archive.extractall(extract_dir, filter="data")

        entries = [os.path.join(extract_dir, name) for name in os.listdir(extract_dir)]
        dirs = [path for path in entries if os.path.isdir(path)]
        if len(dirs) != 1:
            raise SystemExit(f"expected a single top-level directory in {key} {version}")

        os.replace(dirs[0], dest)
        print(f"{key} {version}: verified and extracted to {dest}")


def patch_unrar_fd_open() -> None:
    version = versions["unrar"]["version"]
    file_cpp = os.path.join(dest_root, f"unrar-{version}", "file.cpp")
    with open(file_cpp, "r", encoding="utf-8") as handle:
        source = handle.read()
    if "RARMOD_FD_SHIM_BEGIN" in source:
        return
    needle = "  int handle=open(NameA.c_str(),flags);"
    replacement = """  int handle=-1;
  // RARMOD_FD_SHIM_BEGIN: reuse an already-open SAF descriptor instead of
  // reopening /proc/self/fd through storage permissions.
  if (NameA.compare(0, 14, "/proc/self/fd/") == 0) {
    int sourceFd=0;
    for (const char *p=NameA.c_str()+14; *p>='0' && *p<='9'; ++p)
      sourceFd=sourceFd*10+(*p-'0');
    if (sourceFd>0) {
      handle=dup(sourceFd);
      if (handle>=0)
        lseek(handle,0,SEEK_SET);
    }
  } else
    handle=open(NameA.c_str(),flags);
  // RARMOD_FD_SHIM_END"""
    if needle not in source:
        raise SystemExit(f"unrar fd patch failed: expected code not found in {file_cpp}")
    with open(file_cpp, "w", encoding="utf-8") as handle:
        handle.write(source.replace(needle, replacement, 1))
    print(f"unrar {version}: applied SAF fd open shim")


patch_unrar_fd_open()
PY
