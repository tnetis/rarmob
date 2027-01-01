# AGENTS.md — Rarmob maintenance guide

This file tells future contributors and AI agents how Rarmob is built, what must
not be broken, and how to continue development safely. Keep it updated whenever
architecture, commands, dependencies or release steps change.

## 1. What Rarmob is

Rarmob is a lightweight, privacy-first Android archive extractor. It is
offline, has **zero Android permissions** and extracts archives directly into a
user-selected Storage Access Framework (SAF) folder.

- Language/UI: Kotlin, framework Views only, English-only strings. Dark AMOLED
  theme (`#000000` background, folder icons `#F2CC0C`). Main screen is a
  RAR-like SAF browser with a custom no-AndroidX navigation drawer (Commands,
  Favorites, About; no history section).
- Native core: C/C++ via JNI, compiled with the Android NDK in GitHub Actions.
- Target: small APK, fast startup, no network stack at all.
- Current state: **Phase 0 + Phase 1 + Phase 2 implemented**.
  - libarchive 3.8.12: ZIP (including AES/ZipCrypto via mbedTLS), TAR, GZ,
    BZ2, XZ, ZSTD.
  - PLzmaSDK 1.6.1: 7z listing/extraction including encrypted headers/content.
  - UnRAR 7.3.3 (RARLAB): RAR/RAR5 listing/extraction including encrypted
    headers/content, passwords and solid archives (single-volume only).
- Planned: Phase 3 (release signing, tag publishing, further hardening).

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
6. **Pinned, verified native sources.** Every native source is pinned by
   version, upstream URL and SHA-256 in `native/versions.json`. Fetch with
   `scripts/fetch-native.sh`, build dependencies with
   `scripts/build-native-deps.sh`. Never commit `.so`/`.aar`/prebuilt binaries
   and never fetch unpinned branches.
7. **Licenses.** Current components and obligations:
   - libarchive (BSD-2-Clause), zlib, bzip2, Zstandard, XZ liblzma (0BSD).
   - PLzmaSDK (MIT, based on public-domain LZMA SDK).
   - UnRAR (UnRAR license): extraction only, **never create RAR archives**.
   - Mbed TLS (Apache-2.0 chosen from dual Apache-2.0/GPL-2.0-or-later).
   - Mbed TLS/UnRAR/bzip2/zstd notices must remain in
     `THIRD_PARTY_NOTICES.md`; UnRAR requires the full license paragraph.
   Update notices and this file whenever a component is added or upgraded.
8. **No secrets in the repository.** Never commit keystores, passwords, tokens
   or PATs. Do not put tokens in `.git/config`, remote URLs, docs or logs.
9. **Security defaults.** Every extracted path passes through
   `PathSanitizer.sanitize()` before touching SAF. Reject absolute paths, drive
   prefixes, `..`, NUL/control characters and colons. Never create
   symlinks/hardlinks/special files. Keep streaming extraction, entry limits,
   size limits and ratio checks. Passwords must never be logged, persisted or
   converted to `String`; wipe `CharArray`/`ByteArray` after use.
10. **CI must be green.** A change is not done until
    `.github/workflows/android.yml` passes all steps, including the APK
    zero-permission verification, unit tests and release minification.

## 3. Repository map

```text
rarmob/
├── .github/workflows/android.yml   # deps, build, tests, lint, APK verify
├── app/
│   ├── build.gradle.kts            # AGP 8.7.3, Kotlin 2.0.21, minSdk 26
│   ├── proguard-rules.pro          # keep JNI bridge names/callbacks
│   └── src/
│       ├── main/AndroidManifest.xml
│       ├── main/java/app/rarmob/
│       │   ├── BrowserActivity.kt  # launcher, SAF browser + custom drawer
│       │   ├── MainActivity.kt     # extraction screen (also ACTION_VIEW)
│       │   ├── extract/            # models, format dispatch, sanitizer, SAF
│       │   ├── nativebridge/       # NativeArchive + ExtractCallback JNI API
│       │   ├── ui/                 # BrowserAdapter + EntryAdapter
│       │   └── util/               # formatting, URI, password helpers
│       ├── main/res/               # layouts, English strings, dark theme
│       └── test/                   # JVM unit tests (JUnit 4)
├── native/
│   ├── CMakeLists.txt              # libarchive + PLzmaSDK + UnRAR + JNI
│   ├── rarmob_jni.c                # libarchive JNI + detectFormat
│   ├── rarmob_java.{hpp,cpp}       # shared JNI callback/line-list helpers
│   ├── rarmob_unrar.cpp            # RAR JNI wrapper (UnRAR DLL API)
│   ├── rarmob_7z.cpp               # 7z JNI wrapper + custom PLzmaSDK stream
│   ├── versions.json               # pinned source versions + SHA-256
│   ├── third_party/                # git-ignored downloaded sources
│   ├── deps/                       # git-ignored per-ABI static deps
│   └── build-deps/                 # git-ignored dependency build trees
├── scripts/
│   ├── fetch-native.sh             # downloads + verifies all native sources
│   ├── build-native-deps.sh        # cross-compiles mbedtls/xz/zstd/bzip2
│   └── verify-apk.sh               # fails if APK declares any permission
├── docs/{PRIVACY.md,SECURITY.md}
├── THIRD_PARTY_NOTICES.md
├── README.md
└── LICENSE                         # Apache-2.0
```

## 4. Architecture

### Flow
1. `BrowserActivity` is the launcher. It shows a dark AMOLED file browser
   backed by a user-granted SAF tree (`ACTION_OPEN_DOCUMENT_TREE`). The custom
   drawer has Commands (Open folder/Open archive), Favorites (Device storage /
   SD card shortcuts that open the system folder picker at that volume) and
   About; **there is deliberately no history/recent list**. Tapping a folder
   enters it, back steps up, and the bottom bar shows the current path.
   Tapping an archive launches `MainActivity` with `EXTRA_ARCHIVE_URI`; the
   toolbar archive icon uses the system file picker directly.
2. `MainActivity` is also exported as an `ACTION_VIEW` target for archive MIME
   types (ZIP, RAR, 7z, TAR, GZ, BZ2, XZ, ZSTD, JAR, octet-stream), so other
   file managers can open an archive in Rarmob (once/always via Android's
   chooser). It takes the read URI permission and reads the archive.
3. `ArchiveReader.inspect()` reads the archive magic via
   `NativeArchive.detectFormat(fd)`:
   - `1` = RAR (`Rar!\x1A\x07...`) → `listRar`
   - `2` = 7z (`7z\xBC\xAF\x27\x1C`) → `list7z`
   - `0` = everything else → `list` (libarchive)
4. Native returns an array of ASCII lines `type|size|encrypted|hex(path)`;
   Kotlin parses and displays them. If inspection fails (e.g. encrypted 7z/RAR
   headers), the UI shows **Reload archive**; the user can enter a password and
   tap it to inspect again.
5. `ArchiveReader.extract()` dispatches to the same engine selected during
   inspection (using the destination tree picked in `MainActivity`) and
   passes `SafDestination` as `ExtractCallback`.
6. Native calls back into Kotlin on the worker thread:
   - `makeDirectory(pathHex)` → creates folders via `DocumentsContract`.
   - `openFile(pathHex, size)` → creates a document and returns a detached
     write fd. Native owns and closes it. Returns `-1` to skip.
   - `onProgress(totalBytes)`, `isCancelled()`.
7. All engines stream directly into the destination fd and enforce limits.
   No whole-entry memory buffering and no temp files.
8. On cancellation/error, Kotlin calls `SafDestination.rollback()`.

### Engine specifics
- **libarchive**: `archive_read_open_fd` on a dup of the SAF fd; filters gzip,
  bzip2, lzma, xz, zstd; formats zip, tar, raw. Encrypted ZIP works through
  mbedTLS. `archive_read_data_block` is written with `pwrite` at block offsets.
- **UnRAR**: uses the official DLL API. The archive is opened through
  `/proc/self/fd/<dupfd>`; `scripts/fetch-native.sh` applies a tiny build-time
  patch to `unrar/src/file.cpp` (marker `RARMOD_FD_SHIM_BEGIN`) replacing the
  `open()` of that virtual path with `dup(fd)` so no storage permission is
  needed even on SD cards. Extraction runs with
  `RARProcessFile(..., RAR_TEST, ...)` so `UCM_PROCESSDATA` streams unpacked
  bytes without writing files. Password prompts use `UCM_NEEDPASSWORDW`
  (UTF-8→wchar_t conversion in `rarmob_java.cpp`). RAR dictionaries >512 MiB
  are rejected via `UCM_LARGEDICT`. Multi-volume requests abort with a clear
  error. If upstream `file.cpp` changes, update the patch needle in
  `fetch-native.sh`.
- **7z/PLzmaSDK**: input uses `makeSharedInStream` callbacks over a dup fd.
  `CallbackOutStream` (subclass of `plzma::OutStreamBase`, using private headers
  from the pinned PLzmaSDK source) calls Kotlin `openFile` lazily in `open()`
  and writes directly to the returned fd. All items are mapped in an
  `ItemOutStreamArray`; directories are created before extraction. PLzmaSDK is
  built inside the main CMake project with default options; keep
  `rarmob`'s `LIBPLZMA_*` compile definitions compatible with those options.

### Threading
- Single-thread `ExecutorService` in `MainActivity`; UI updates use a main
  `Handler`. No coroutines/AndroidX. `configChanges` keeps the Activity alive
  across rotation; the password field has `saveEnabled=false`.
- Native wrappers resolve JNI methods on the calling thread and use a global
  callback ref plus attach/detach helpers for safety. Java exceptions thrown by
  Kotlin callbacks are captured, extraction is aborted, and the original
  exception is rethrown after native cleanup.
- A process kill cancels extraction; no foreground service is used.

### Native bridge contract
`app.rarmob.nativebridge.NativeArchive` (kept by ProGuard):
- `detectFormat(fd): Int`
- `list(fd, password)` / `extract(fd, password, maxTotalBytes, maxEntries, cb)` (libarchive)
- `listRar(...)` / `extractRar(...)`
- `list7z(...)` / `extract7z(...)`
`ExtractCallback` method names/signatures are looked up by JNI. Update both
sides together and keep the ProGuard rules.

## 5. Development workflow

1. Edit files.
2. Commit and push to GitHub (branch or PR).
3. Watch GitHub Actions (`gh run list`, `gh run watch` if `gh` is available).
4. Download the `rarmob-debug-apks` artifact and install the APK matching the
   device ABI (`arm64-v8a` most phones; `armeabi-v7a` older devices; universal
   APK for convenience).

CI commands (run only in Actions):

```bash
./scripts/fetch-native.sh
./scripts/build-native-deps.sh
./gradlew --no-daemon --stacktrace testDebugUnitTest lintDebug assembleDebug assembleRelease
./scripts/verify-apk.sh \
  app/build/outputs/apk/debug/*.apk \
  app/build/outputs/apk/release/*.apk
```

CI caches `native/third_party` and `native/deps` keyed by `native/versions.json`
and the two native scripts. If you change those, the cache key changes
automatically. `verify-apk.sh` must print no `uses-permission` lines and must
find native libraries in debug and release APKs. Keep lint clean; do not add
`lintOptions { abortOnError = false }`. Release is currently debug-signed on
purpose so test APKs are installable from CI; Phase 3 replaces that with a real
release keystore from secrets and removes this temporary signing config.

## 6. How to extend

### Add or update a native engine / dependency
1. Add/update version, upstream release URL and SHA-256 in
   `native/versions.json`.
2. Extend `scripts/fetch-native.sh` if the source archive layout needs special
   handling; it verifies SHA-256 with Python and extracts into
   `native/third_party/<key>-<version>`.
3. If it is a CMake dependency needed by libarchive (codec/crypto), extend
   `scripts/build-native-deps.sh` to cross-compile/install it into
   `native/deps/<abi>`, then wire the path/cache variables in
   `native/CMakeLists.txt`.
4. For a new extraction engine: add `add_library(...)` or import target in
   `native/CMakeLists.txt`, link it into `rarmob`, add wrapper files, update
   `NativeArchive` + `ArchiveReader`/`ArchiveFormat` dispatch, and keep the same
   `ExtractCallback` contract and path sanitization.
5. For UnRAR/PLzmaSDK updates: re-check the wrappers against upstream API
   changes (DLL structs/error codes, PLzmaSDK private `OutStreamBase` layout,
   optional macros). Update `THIRD_PARTY_NOTICES.md`, `AGENTS.md` and
   `docs/SECURITY.md`.
6. Never skip checksum verification and never commit prebuilt libraries.

### Add a format
Prefer an authoritative upstream engine. Detect its magic in `detectFormat` (C)
and map it to a new `ArchiveFormat` + `ArchiveReader` branch. Verify listing and
extraction on encrypted and malicious samples. Keep new formats inside the
existing streaming callback model.

### Change the UI
Use framework Views and `res/layout/*.xml`; keep all strings in English in
`values/strings.xml`. Do not add AndroidX or Compose. Use vector drawables for
icons. Keep the dark theme colors in `colors.xml`/`themes.xml`.

## 7. Security checklist for every change

- [ ] Manifest still has zero `<uses-permission>` entries.
- [ ] No network/telemetry/ads dependencies; no WebView; no DexClassLoader.
- [ ] All entry paths validated via `PathSanitizer`; symlinks and special
      entries skipped (including hardlink/symlink metadata on regular files).
- [ ] Limits still enforced: 100k entries, 8 GiB total, native per-engine size
      caps, 7z/RAR ratio checks, RAR dictionary cap.
- [ ] Passwords only as `CharArray`/`ByteArray`; wiped; never logged or saved.
- [ ] `allowBackup=false`, data extraction rules, cleartext disabled.
- [ ] Native sources pinned by SHA-256; no prebuilt binaries committed.
- [ ] Unit tests updated; `verify-apk.sh` still passes both variants.
- [ ] ProGuard keep rules match any JNI changes.

## 8. Release process (Phase 3)

- Bump `versionCode`/`versionName` in `app/build.gradle.kts`.
- Tag `vX.Y.Z`; CI builds `assembleRelease` and, when keystore secrets exist
  (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), signs
  the release APK and attaches it to a GitHub Release.
- Never commit the keystore. Keep release minification enabled.
- Verify the released APK with `verify-apk.sh` before publishing.

## 9. Known limitations (through Phase 2)

- Multi-volume RAR/7z archives are not supported by the UI yet; next-volume
  RAR requests produce a clear error.
- RAR dictionary sizes above 512 MiB are rejected.
- Encrypted header archives require entering the password and tapping
  **Reload archive**; there is no automatic password retry dialog yet.
- Some exotic 7z/zip methods may be unsupported by the selected engine and
  surface as an error.
- File timestamps and permissions are not preserved (SAF limitation).
- Extraction stops if the process is killed; no foreground service.
