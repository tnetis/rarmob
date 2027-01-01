# Rarmob Security Notes

## Threat model

Rarmob treats archive files as untrusted input. A malicious archive may try to
write outside the selected destination, create links or special files, exhaust
storage, exploit a parser bug, or trick the user into leaking a password.

## Defenses implemented in Phase 1

- **No network access:** the manifest declares zero permissions; CI fails if
  any permission appears in the APK.
- **SAF-scoped writes:** output is created only inside the user-selected
  document tree using `DocumentsContract`. No filesystem path is used for
  destination writes.
- **Path validation:** `PathSanitizer` rejects absolute paths, Windows drive
  prefixes, `..`, NUL/control characters, colons and overlong segments. Both
  listing display and extraction sanitize paths; only sanitized paths reach
  SAF.
- **Entry type filtering:** native extraction only handles regular files and
  directories. Symlinks, hardlinks, devices and other special entries are
  skipped.
- **Bounded streaming:** all data is streamed in blocks with no in-memory
  archive extraction and no temporary files.
- **Limits:** maximum 100,000 entries, 8 GiB total output, per-entry overflow
  checks and a compression-ratio guard (ratio > 1000 after 64 MiB in one
  entry) abort extraction.
- **Password handling:** passwords are entered into a non-saved field,
  converted to UTF-8 without creating a `String`, passed to native code, and
  both char/byte buffers are wiped. Native buffers are wiped before free.
- **Native hardening:** PIE, RELRO/NOW, hidden visibility, stack protector,
  dead-code elimination, stripped release libraries, and pinned SHA-256
  verified libarchive source. No prebuilt third-party binaries.
- **Rollback:** on cancellation or error, created output documents are
  deleted on a best-effort basis.
- **App privacy:** backup disabled, cleartext traffic disabled, release build
  minified, no logs.

## Known gaps / later phases

- Encrypted archives and RAR/7z engines are not included in Phase 1. The
  password field exists but crypto backends are disabled.
- File metadata (timestamps, permissions) is not restored.
- Extraction stops if the process is killed by the system; there is no
  foreground service.

## Reporting

Open a private security advisory on the GitHub repository if available, or
contact the maintainer directly. Include reproduction steps and a minimal
malicious archive when possible. Do not attach real secrets.
