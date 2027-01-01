# AGENTS.md — Rarmob maintenance guide

This file tells future contributors and AI agents how Rarmob is built, what must
not be broken, and how to continue development safely. Keep it updated whenever
architecture, commands, dependencies or release steps change.

## 1. What Rarmob is

Rarmob is a lightweight, privacy-first Android archive extractor. It is
offline, has **zero Android permissions** and extracts archives directly into a
user-selected Storage Access Framework (SAF) folder.

- Language/UI: Kotlin, framework Views only, English-only strings.
- Native core: C/C++ via JNI, built with the Android NDK in GitHub Actions.
- Target: small APK (<5 MB per ABI), fast startup, no network stack at all.
- Scope of current implementation: Phase 0 + Phase 1 (ZIP/TAR/GZ/TAR.GZ).
- Planned: Phase 2 (RAR via official UnRAR, 7z via 7-Zip decoder, BZ2/XZ/ZSTD,
  passwords) and Phase 3 (release signing, hardening).

Do not copy the RARLAB app, its brand, icons or assets. "Rarmob" is an
independent project.

## 2. Non-negotiable rules

1. **Zero permissions.** `app/src/main/AndroidManifest.xml` must not contain
   `<uses-permission>`. Never add `INTERNET`, `ACCESS_NETWORK_STATE`, storage
   permissions, `POST_NOTIFICATIONS` or foreground-service permissions without
   an explicit product decision and updated CI checks.
2. **Offline and private.** No network libraries, telemetry, ads, crash
   reporting, WebViews or dynamic code loading. No history or recent-files
   list of user archives. `allowBackup=false` and backup rules must stay.
3. **Lightweight UI.** Use Android framework Views (`android.widget.*`,
   layouts in XML). Do not add Compose, Material Components, AndroidX UI
   libraries or other UI dependencies. Prefer `java.util.concurrent`/platform
   APIs over coroutine libraries unless there is a strong reason.
4. **UI and docs in English.** All user-visible strings live in
   `app/src/main/res/values/strings.xml` and are English-only. Code,
   comments, docs and commit messages in English. Conversation with the user
   may be in Spanish.
5. **No local compilation workflow.** The supported build is GitHub Actions.
   Do not add instructions that require Android Studio or a local SDK. The
   Gradle wrapper and CI workflow are the source of truth.
6. **Pinned, verified native sources.** Native engines are downloaded from
   upstream releases with version + SHA-256 in `native/versions.json` by
   `scripts/fetch-native.sh`. Never commit prebuilt `.so`/`.aar` binaries and
   never fetch unpinned `master` branches. Prefer upstream sources over
   third-party forks.
7. **Licenses.** Current: libarchive (BSD-2-Clause) + system zlib. Future:
   UnRAR official (UnRAR license, extraction only, never create RAR archives)
   and 7-Zip decoder (LGPL 2.1 + unRAR restriction). Update
   `THIRD_PARTY_NOTICES.md` and include license texts whenever a component is
   added or upgraded. Do not add RAR compression.
8. **No secrets in the repository.** Never commit keystores, passwords, tokens
   or PATs. Do not put tokens in `.git/config`, remote URLs, docs or logs.
   CI uses `GITHUB_TOKEN` only through GitHub's built-in context.
9. **Security defaults.** Every extracted path passes through
   `PathSanitizer.sanitize()` before touching SAF. Reject absolute paths,
   drive prefixes, `..`, NUL/control characters and colons; strip trailing
   slashes only by normalisation. Never create symlinks/hardlinks/special
   files. Keep streaming extraction, entry limits, size limits and ratio
   checks. Passwords must never be logged, persisted or converted to `String`;
   wipe `CharArray`/`ByteArray` after use.
10. **CI must be green.** A change is not done until
    `.github/workflows/android.yml` passes all steps, including the APK
    zero-permission verification and unit tests.

## 3. Repository map

```text
rarmob/
├── .github/workflows/android.yml   # build, tests, lint, APK verification
├── app/
│   ├── build.gradle.kts            # AGP 8.7.3, Kotlin 2.0.21, minSdk 26
│   ├── proguard-rules.pro          # keep JNI bridge names
│   └── src/
│       ├── main/AndroidManifest.xml
│       ├── main/java/app/rarmob/
│       │   ├── MainActivity.kt     # single Activity, SAF pickers, threading
│       │   ├── extract/            # models, parser, sanitizer, SAF writer
│       │   ├── nativebridge/       # NativeArchive + ExtractCallback JNI API
│       │   ├── ui/                 # EntryAdapter
│       │   └── util/               # formatting, URI, password helpers
│       ├── main/res/               # layouts, English strings, dark theme
│       └── test/                   # JVM unit tests (JUnit 4)
├── native/
│   ├── CMakeLists.txt              # builds librarmob.so linking archive_static
│   ├── rarmob_jni.c                # JNI entry points and streaming extraction
│   ├── versions.json               # pinned native versions + SHA-256
│   └── third_party/                # git-ignored downloaded sources
├── scripts/
│   ├── fetch-native.sh             # downloads + verifies libarchive
│   └── verify-apk.sh               # fails if APK declares any permission
├── docs/{PRIVACY.md,SECURITY.md}
├── THIRD_PARTY_NOTICES.md
├── README.md
└── LICENSE                         # Apache-2.0
```

## 4. Architecture

### Flow
1. `MainActivity` opens SAF pickers (`ACTION_OPEN_DOCUMENT`,
   `ACTION_OPEN_DOCUMENT_TREE`) and persists read/write grants.
2. `ArchiveReader.inspect()` opens the archive PFD and calls
   `NativeArchive.list(fd, password)`. Native returns an array of lines
   `type|size|encrypted|hex(path)`; Kotlin parses and displays them.
3. `ArchiveReader.extract()` calls `NativeArchive.extract(...)` with an
   `ExtractCallback` implemented by `SafDestination`.
4. Native calls back into Kotlin on the worker thread:
   - `makeDirectory(pathHex)` → creates folders via `DocumentsContract`.
   - `openFile(pathHex, size)` → creates a document and returns a detached
     write file descriptor. Native owns and closes it. Returns `-1` to skip.
   - `onProgress(totalBytes)`, `isCancelled()`.
5. Native streams `archive_read_data_block()` directly into the destination
   descriptor using `pwrite`, enforcing limits. It never loads whole entries
   into memory and never creates temp files.
6. On cancellation/error, Kotlin calls `SafDestination.rollback()` to delete
   documents created in that session (best effort).

### Threading
- Single-thread `ExecutorService` in `MainActivity`; UI updates use a main
  `Handler`. No coroutines/AndroidX. `configChanges` keeps the Activity alive
  across rotation; the password field has `saveEnabled=false`.
- A process kill cancels extraction; no foreground service is used.

### Native bridge contract
`app.rarmob.nativebridge.NativeArchive` (kept by ProGuard):
- `list(fd: Int, password: ByteArray?): Array<String>`
- `extract(fd, password, maxTotalBytes, maxEntries, callback): Int`
  returning `0` success, `1` cancelled, negative/exception on error.
`ExtractCallback` method names/signatures are looked up by JNI. Update both
sides together and add a keep rule if the API changes.

## 5. Development workflow

1. Edit files.
2. Commit and push to GitHub (branch or PR).
3. Watch GitHub Actions. To inspect logs with `gh` if available:
   `gh run list`, `gh run watch`. No local Android SDK is expected.
4. Download the `rarmob-debug-apks` artifact and install the APK matching the
   device ABI (`arm64-v8a` most phones; `armeabi-v7a` older devices;
   universal APK for convenience).

CI commands (run only in Actions):

```bash
./scripts/fetch-native.sh
./gradlew --no-daemon --stacktrace testDebugUnitTest lintDebug assembleDebug assembleRelease
./scripts/verify-apk.sh \
  app/build/outputs/apk/debug/*.apk \
  app/build/outputs/apk/release/*.apk
```

`verify-apk.sh` must print no `uses-permission` lines and must find native
libraries in both debug and release APKs. Keep lint clean; do not add
`lintOptions { abortOnError = false }`. The unsigned release build exercises
R8 and the JNI keep rules; keep it enabled in CI.

## 6. How to extend

### Add or update a native engine
1. Put version, upstream release URL and SHA-256 in `native/versions.json`.
2. Extend `scripts/fetch-native.sh` to verify and extract it (never skip the
   checksum; use `sha256sum -c`).
3. Build it statically in `native/CMakeLists.txt` with only needed codecs from
   the Android NDK; disable tools, tests and install targets.
4. Add JNI functions in `native/rarmob_jni.c` and Java/Kotlin declarations in
   `nativebridge/`. Keep callback method names in sync and update
   `app/proguard-rules.pro`.
5. Enforce the same path sanitization and limits for new formats. Never pass
   raw entry paths to SAF.
6. Add fixtures/tests, update `THIRD_PARTY_NOTICES.md`, `AGENTS.md` and
   `docs/SECURITY.md`.

### Update the pinned libarchive version
Update `native/versions.json` (version, URL, SHA-256) and run CI. Check the
upstream release notes and update `THIRD_PARTY_NOTICES.md` if the license text
changed. If libarchive CMake options change, adapt the option block in
`native/CMakeLists.txt`.

### Add a new format
Prefer an authoritative upstream engine instead of reimplementing parsers.
Wire detection/list/extract through the existing `ArchiveReader` +
`ExtractCallback` path. Ensure listing handles encrypted headers when
supported, and show clear English errors for unsupported methods.

### Change the UI
Use framework Views and `res/layout/*.xml`; keep all strings in English in
`values/strings.xml`. Do not add AndroidX or Compose. Use vector drawables for
icons. Keep the dark theme colors in `colors.xml`/`themes.xml`.

## 7. Security checklist for every change

- [ ] Manifest still has zero `<uses-permission>` entries.
- [ ] No network/telemetry/ads dependencies; no WebView; no DexClassLoader.
- [ ] All entry paths validated via `PathSanitizer`; symlinks and special
      entries skipped.
- [ ] Limits still enforced: `MAX_ENTRIES` (100k), `MAX_TOTAL_BYTES` (8 GiB in
      Kotlin), native size cap and compression-ratio check.
- [ ] Passwords only as `CharArray`/`ByteArray`; wiped; never logged or saved.
- [ ] `allowBackup=false`, data extraction rules, cleartext disabled.
- [ ] Native sources pinned by SHA-256; no prebuilt binaries committed.
- [ ] Unit tests updated; `verify-apk.sh` still passes.
- [ ] ProGuard keep rules match any JNI changes.

## 8. Release process (Phase 3)

- Bump `versionCode`/`versionName` in `app/build.gradle.kts`.
- Tag `vX.Y.Z`; CI builds `assembleRelease` and, when keystore secrets exist
  (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), signs
  the release APK and attaches it to a GitHub Release.
- Never commit the keystore. Keep release minification enabled.
- Verify the released APK with `verify-apk.sh` before publishing.

## 9. Known limitations (Phase 1)

- Only ZIP, TAR, GZ and TAR.GZ are supported; encrypted entries are not
  supported yet (the password field is wired but crypto backends are disabled).
- 7z, RAR, BZ2, XZ and ZSTD require Phase 2 engines.
- File timestamps and permissions are not preserved (SAF limitation).
- Multi-volume archives are not supported yet.
- Extraction stops if the process is killed; no foreground service.
