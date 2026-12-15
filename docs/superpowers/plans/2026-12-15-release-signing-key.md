# Release signing key with APK Signature Scheme v3 rotation — Implementation Plan

**Goal:** sign both Replaybox APKs (debug and release) with a real release key, rotated from the current
debug key through an APK Signature Scheme v3 lineage, so that devices running v1.0.1 (signed with the
debug key) update in place without uninstalling. ROADMAP « Profils (1.1.0) », item « Clé de signature
de release ».

**Decisions (owner, 2026-12-15, not reopened):**

- Signing kit outside the repo in `%USERPROFILE%\.replaybox\signing\`: `replaybox-release.jks` (new key,
  alias `replaybox`), `debug-legacy.keystore` (copy of `~/.android/debug.keystore`, alias
  `androiddebugkey`, kept forever), `replaybox.lineage` (`apksigner rotate`).
- Paths and passwords come from the Gradle properties `replaybox.signing.*` in
  `%USERPROFILE%\.gradle\gradle.properties` (never committed). No property → today's debug signing,
  unchanged (CI, fresh clones).
- With the kit, debug and release APKs are re-signed by `apksigner` (build-tools 33.0.0): old signer,
  `--next-signer` new signer, `--lineage`, `--min-sdk-version 26`, `--rotation-min-sdk-version 28`
  (the 33 default would leave the API 30 box on the old key). Passwords via `env:`, never on a command
  line or in a log.
- `scripts/create-signing-key.ps1`, run by the owner himself, builds the kit and appends the properties.
- `scripts/release.ps1` refuses to build without the kit and verifies both APKs before tagging.

## Files

| File | Change |
|---|---|
| `app/build.gradle.kts` | Read `replaybox.signing.*`; when complete, append a re-sign step (`doLast`) to `packageDebug` / `packageRelease` that runs `apksigner.jar` from build-tools 33.0.0 through `javaexec`, passwords in the child environment. Partial kit → build error. `-Preplaybox.signing.required` without kit → build error. Comment updated. |
| `scripts/create-signing-key.ps1` | New. keytool (RSA 4096, alias `replaybox`), copy of the debug keystore, `apksigner rotate`, `Read-Host -AsSecureString`, properties appended only if absent, refuses to overwrite a kit, ends with the backup warning. |
| `scripts/release.ps1` | Passes `-Preplaybox.signing.required=true`; runs `apksigner verify --verbose --print-certs` and `apksigner lineage --print-certs` on both APKs (v2 and v3 true, lineage of 2 certificates) before tagging. Header updated. |
| `SPEC.md` | « Releases »: the signing paragraph describes the kit and the rotation. |

## Steps

1. Plan (this file), commit.
2. `app/build.gradle.kts` re-sign step.
3. `scripts/create-signing-key.ps1`.
4. `scripts/release.ps1` and `SPEC.md`.
5. Checks below, then PR on `main` (not merged).

## Checks

- Without the kit: `./gradlew --no-daemon testDebugUnitTest assembleDebug assembleRelease` green;
  `apksigner verify --print-certs` shows the debug certificate only, as today.
- With a throwaway kit in a temp dir (own new key + a copy of the debug keystore + a lineage, properties
  passed with `-P`): same build green; `apksigner verify --verbose --print-certs` shows v2 by the old
  certificate, v3 by the new one, and `apksigner lineage --print-certs` shows old → new.
- AVD `replaybox_tablet` (lock `%TEMP%\replaybox-avd.lock`, 15 min budget): install v1.0.1 release from
  GitHub, launch, `adb install -r` the rotated release APK (no uninstall, `firstInstallTime` unchanged,
  app starts), then the rotated debug APK over it; uninstall. Never the Bbox nor the Pixel.
- Never touch the real `%USERPROFILE%\.replaybox\` nor `%USERPROFILE%\.gradle\gradle.properties`.
