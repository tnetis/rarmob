# Rarmob

Rarmob is a small, private, offline archive extractor for Android. It has no
network permission, no analytics, no ads and no storage permissions: archives
and destination folders are chosen through Android's Storage Access Framework.

The UI is English-only by design. The app is built in C/C++/Kotlin with native
extraction engines and is compiled only in GitHub Actions; no local Android
build is required.

## Status

Phases 0, 1 and 2 are implemented:

- **Native extraction core (JNI)** built from pinned, SHA-256 verified sources.
- **Formats:** ZIP (including AES/ZipCrypto encryption), TAR, GZ, BZ2, XZ,
  ZSTD, 7z (including encrypted headers/content) and RAR/RAR5 (including
  encrypted headers, passwords and solid archives).
- **Passwords:** optional password field; encrypted-header archives can be
  reloaded after entering the password.
- **Privacy:** zero Android permissions, no network code, no backup, no logs,
  no temp files, password buffers wiped after use.
- **Security:** path sanitization, symlink/hardlink/special-entry skipping,
  entry/size limits, compression-ratio checks, streaming directly to SAF file
  descriptors, best-effort rollback on cancel/error.
- **Lightweight:** framework Views only, no Compose/AndroidX UI, R8 release
  build, per-ABI APKs.
- **UI:** dark AMOLED (`#000000`) RAR-style SAF browser with yellow folder
  icons (`#F2CC0C`), custom navigation drawer (Commands, Favorites, About; no
  history) and an extraction screen.
- **Open with:** `MainActivity` handles `ACTION_VIEW` for archive MIME types so
  Rarmob appears in Android's chooser from other file managers.
- **CI:** GitHub Actions builds, tests, lints, verifies zero permissions in
  debug and release APKs and uploads artifacts.

Current limitations:

- Multi-volume archives are not supported yet (single archive file at a time).
- RAR dictionaries above 512 MiB are rejected to protect device memory.
- File timestamps, permissions and symlinks are not restored (SAF limitation).
- Extraction stops if the Android process is killed; there is no foreground
  service.

## Build

Push to `main` or open a pull request. GitHub Actions runs:

```bash
./scripts/fetch-native.sh
./scripts/build-native-deps.sh
./gradlew --no-daemon --stacktrace testDebugUnitTest lintDebug assembleDebug assembleRelease
./scripts/verify-apk.sh \
  app/build/outputs/apk/debug/*.apk \
  app/build/outputs/apk/release/*.apk
```

Per-ABI debug APKs (`app-arm64-v8a-debug.apk`, `app-armeabi-v7a-debug.apk`) and
a universal debug APK are available as the `rarmob-debug-apks` workflow
artifact. Optimized release APKs (R8, currently signed with the debug key so
they can be sideloaded for testing until Phase 3 configures a release keystore)
are attached as `rarmob-release-apks`.

## Layout

- `app/` — Kotlin UI, SAF destination mapping, archive models and unit tests.
- `native/` — JNI bridge and engine wrappers, CMake configuration, pinned
  versions (`versions.json`) and git-ignored downloaded sources/build output.
- `scripts/` — source fetching, native dependency building and APK verification.
- `docs/` — privacy and security notes.
- `AGENTS.md` — maintenance and continuation guide.

## License

The project is licensed under Apache-2.0. Third-party components and their
licenses are listed in `THIRD_PARTY_NOTICES.md`.
