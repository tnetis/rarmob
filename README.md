# Rarmob

Rarmob is a small, private, offline archive extractor for Android. It has no
network permission, no analytics, no ads and no storage permissions: archives
and destination folders are chosen through Android's Storage Access Framework.

The UI is English-only by design. The app is built in C/Kotlin with native
extraction engines and is compiled only in GitHub Actions; no local Android
build is required.

## Status

Phase 0 and Phase 1 are implemented:

- Native extraction core (JNI) built from pinned libarchive source.
- ZIP, TAR, GZ and TAR.GZ extraction (unencrypted archives).
- Archive inspection and entry list preview.
- Direct streaming to a SAF destination tree; no storage permissions.
- Path sanitization, symlink/special-entry skipping, entry/size limits and
  compression-ratio checks.
- Minimal dark UI using framework Views (no Compose, no AndroidX).
- Unit tests for path, filename and line-parsing logic.
- GitHub Actions builds, tests, lints, verifies zero permissions and uploads
  per-ABI/universal debug APKs.

Planned in later phases:

- Phase 2: official UnRAR (RAR/RAR5, passwords, multi-volume), 7-Zip decoder
  for encrypted 7z, BZ2/XZ/ZSTD, encrypted ZIP support.
- Phase 3: release signing, release workflow and further hardening.

## Build

Push to `main` or open a pull request. GitHub Actions runs:

```bash
./scripts/fetch-native.sh
./gradlew --no-daemon testDebugUnitTest lintDebug assembleDebug assembleRelease
./scripts/verify-apk.sh \
  app/build/outputs/apk/debug/*.apk \
  app/build/outputs/apk/release/*.apk
```

Per-ABI debug APKs (`app-arm64-v8a-debug.apk`, `app-armeabi-v7a-debug.apk`) and a
universal debug APK are available as the `rarmob-debug-apks` workflow
artifact. Unsigned release APKs are attached as
`rarmob-release-unsigned-apks`. Do not try to compile locally; the project is
intentionally verified through CI.

## Layout

- `app/` — Kotlin UI, SAF destination mapping, archive models and unit tests.
- `native/` — JNI bridge, CMake configuration and pinned engine versions.
- `scripts/` — source fetching and APK verification.
- `docs/` — privacy and security notes.
- `AGENTS.md` — maintenance and continuation guide.

## License

The project is licensed under Apache-2.0. Third-party components and their
licenses are listed in `THIRD_PARTY_NOTICES.md`.
