# Rarmob Security Notes

## Threat model

Rarmob treats archive files as untrusted input. A malicious archive may try to
write outside the selected destination, create links or special files, exhaust
storage, exploit a parser bug, or trick the user into leaking a password.

## Engines (pinned sources, verified by SHA-256)

- **libarchive 3.8.12** (BSD-2-Clause): ZIP, TAR, GZ, BZ2, XZ, ZSTD and
  encrypted ZIP (with mbedTLS crypto backend).
- **PLzmaSDK 1.6.1** (MIT, based on LZMA SDK): 7z listing and extraction,
  including encrypted headers/content.
- **UnRAR 7.3.3** (UnRAR license, RARLAB): RAR/RAR5 listing and extraction,
  including encrypted headers/content and solid archives. Extraction only; the
  app never creates RAR archives.
- bzip2 1.0.8, XZ Utils 5.8.1, Zstandard 1.5.7, Mbed TLS 3.6.8 support the
  codecs used by libarchive.

No prebuilt third-party binaries are committed; all sources are downloaded by
`scripts/fetch-native.sh`, checksum-verified and compiled for the app's ABIs.

## Defenses implemented

- **No network access:** the manifest declares zero permissions; CI fails if
  any permission appears in a debug or release APK.
- **SAF-scoped writes:** output is created only inside the user-selected
  document tree using `DocumentsContract`. No filesystem path is used for
  destination writes.
- **Path validation:** `PathSanitizer` rejects absolute paths, Windows drive
  prefixes, `..`, NUL/control characters, colons and overlong segments. Only
  sanitized paths reach SAF.
- **Entry type filtering:** only regular files and directories are handled.
  Symlinks, hardlinks, devices and other special entries are skipped by all
  engines.
- **Bounded streaming:** data is streamed through callbacks in blocks with no
  in-memory whole-entry extraction and no temporary files.
- **Limits:** maximum 100,000 entries, 8 GiB total output, overflow checks and
  compression-ratio guards (ratio > 1000 after 64 MiB) abort extraction.
  RAR dictionaries larger than 512 MiB are rejected.
- **Password handling:** passwords are entered into a non-saved field,
  converted to UTF-8 without creating a `String`, passed to native code, and
  char/byte buffers are wiped. Native copies are wiped before free.
- **Native hardening:** PIE, RELRO/NOW, hidden visibility, stack protector,
  dead-code elimination, stripped release libraries, R8 keep rules for the JNI
  bridge.
- **Rollback:** on cancellation or error, created output documents are
  deleted on a best-effort basis.
- **App privacy:** backup disabled, cleartext traffic disabled, release build
  minified, no logs.

## Known gaps / later phases

- Multi-volume archives are rejected when the next volume is needed.
- File metadata (timestamps, permissions) is not restored.
- Extraction stops if the process is killed by the system; there is no
  foreground service.
- Release signing and tag publishing are planned for Phase 3.

## Reporting

Open a private security advisory on the GitHub repository if available, or
contact the maintainer directly. Include reproduction steps and a minimal
malicious archive when possible. Do not attach real secrets.
