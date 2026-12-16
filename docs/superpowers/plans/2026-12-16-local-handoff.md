# Local handoff (1.1.1, PR G) — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:test-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** a later release moves the app from applicationId `com.replaybox` (OLD) to `io.github.ouro84.replaybox`
(NEW): Android sees a new app, with empty storage and no access to OLD's Keystore. com.replaybox 1.1.1 learns to
hand everything over, on the device, to NEW: the household (every Profil with its Progression, épingles, « À
suivre » retraits and settings, tombstones included), the device settings and the TF1+ / M6+ credentials. Never
through Google Drive (owner decision Q28). NEW reads it once at its first launch and says so in one Home notice.

**Source:** owner decision Q28 (local handoff), ROADMAP « Synchro (1.1.1) », CONTEXT.md (Profil, Progression,
Synchro), SPEC « Releases » (one signing kit: v3 release key with its lineage, v2 legacy key).

## Global constraints

- Code, comments, tests, commits in English; UI strings in French (`values/strings.xml`), glossary terms.
- No schema change (Room v8 stays); reuse `RoomSyncStore.snapshot()`, `SyncCodec`, `SyncMerge.merge`,
  `RoomSyncStore.apply`.
- The payload never touches the disk unencrypted, is never logged; every type holding it redacts `toString`.
- Any failure on the import side: nothing half-written that blocks a retry, the done flag stays unset, no crash.
- Gate: `./gradlew --no-daemon testDebugUnitTest assembleDebug`.

## Design

**Build.** Gradle property `replaybox.applicationId` (default `com.replaybox`) sets `applicationId`; `namespace`
stays `com.replaybox`. Package-keyed items move to `${applicationId}`: the update FileProvider authority
(`${applicationId}.updates`, `UpdateInstaller` builds it from `context.packageName`). Room file, prefs files and
encrypted credential files are app-private names, unaffected.

**Export (the app is OLD).** A manifest overlay `src/handoffExport/AndroidManifest.xml`, added to the debug and
release source sets only when the applicationId is OLD, declares:
- `<permission com.replaybox.permission.HANDOFF protectionLevel="signature">`;
- `HandoffProvider`, exported, authority `com.replaybox.handoff`, `android:permission` = HANDOFF (read and write),
  serving one read-only file through `openFile`: a reliable pipe written by a background thread. Insert / update /
  delete / query refuse.
In code, before anything is read: this app is OLD; the calling uid's packages are exactly `[NEW]`; the caller's
signature matches ours (`checkSignatures(myUid, callingUid)`). Otherwise `SecurityException`.

NEW's build has no permission definition and no provider (no duplicate permission, no authority conflict), so a
NEW signed with another key still installs, is refused the permission and gets nothing.

**Payload (format 1).** JSON, `HandoffCodec`:
```json
{ "format": 1,
  "sync": "<SyncCodec.encode(RoomSyncStore.snapshot())>",
  "device": { "currentProfileId": "zoe", "maxHeight": 720, "m6DeviceId": "uuid" },
  "credentials": [ { "providerId": "tf1", "email": "…", "password": "…" } ] }
```
A greater format, or a `sync` document of a greater format, is refused (TooNew), never half-read.
Left out on purpose: the catalogue cache and the Index (rebuilt), Santé (`replaybox_health`, device observations),
the update download cache, the 1.0 settings flag (`legacy_settings_imported`: NEW has no 1.0 keys), the Google
sign-in of the Synchro (Play services grants it per package and signing certificate: NEW signs in again).

**Import (the app is not OLD).** `<queries><package com.replaybox/></queries>` and `<uses-permission HANDOFF>`.
`HandoffImport.run()` at process start, off the main thread, in order:
1. done flag set → skip. OLD not installed → skip. OLD's signature ≠ ours (`checkSignatures`) → skip.
2. local data must be pristine (no Profile, or only a « Foyer » dated `Profiles.PRISTINE_AT` with no settings and
   no rows; no credentials), or a previous attempt must have started writing (`started` marker) → else skip.
3. read the payload (size cap) and decode; any error → failure.
4. claim the write phase (a startup timeout that abandoned the import makes it stop here, nothing written).
5. `started` marker, then `SyncMerge.merge(snapshot, remote, now)` applied by `RoomSyncStore.apply` (one Room
   transaction), device settings, credentials only where absent, then the done flag (`imported_at`).
Steps 5 are idempotent: a failure after the marker is retried at the next launch and merges again (last write
wins), credentials still only where absent.

**Startup gate.** The import starts in `Application.onCreate`. `ProfileRepository`'s first load and Home's first
read of the Providers (the M6+ account caches `hasCredentials`) wait for it, at most 15 s; past that the import is
abandoned before writing and retried next launch.

**UX.** Home notice (status line, top right, with the stale notice and the update chip), not focusable: shown while
the import is done and OLD is still installed. Copy and look through impeccable, within DESIGN.md.

## Tasks

- [x] 1. Build: `replaybox.applicationId`, `${applicationId}.updates`, export manifest overlay.
- [x] 2. `HandoffPayload` + `HandoffCodec` (round trip, too new, redacted `toString`) — tests first.
- [x] 3. Export: `HandoffExport` (payload from the stores) + `HandoffAccess` + `HandoffProvider` — tests: payload
      content, a caller whose package ≠ NEW refused, signature mismatch refused.
- [x] 4. Import: `HandoffImport` + Android peer — tests: no-op when flag set / OLD missing / signature mismatch /
      not pristine; merges into pristine data; credentials absent → present only; failure leaves no partial state.
- [x] 5. Startup gate in `ReplayboxApplication`, `ProfileRepository`, Home.
- [x] 6. Home notice (impeccable), strings, DESIGN.md line.
- [x] 7. SPEC « Transfert local » section, ROADMAP box + migration note.
- [x] 8. Gate green; emulator: OLD with a second Profil, an épingle, fake credentials → NEW gets everything +
      notice; NEW signed with another key gets nothing; uninstall test packages.
- [x] 9. Rebase on origin/main, push, PR.

## Review fixes (PR #92)

- [x] B1. Home reads the Providers only after the gate (`Providers.afterHandoff()`); the import and the
  accounts share one `CredentialStore` per account; encrypted prefs open under one lock (`EncryptedPrefs`).
- [x] S1. `pending` mark: an owed import merges later instead of `NOT_PRISTINE`; `OLD_OUTDATED` and the
  « Mets à jour l'ancienne Replaybox » notice.
- [x] S2. `HandoffSigner`: the release certificate by SHA-256 on API 28+, both sides.
- [x] S3. Every import write committed before the done flag (`saveNow`, `selectNow`, `saveNow` of the cap).
- [x] S4. com.replaybox shows « Replaybox a déménagé » once the new package is installed; Home notice copy.
- [x] S5. Tests: ordering, `beforeFirstLoad`, the writer (`HandoffProvider.serve`; the real pipe on the AVD), manifest checks at every assemble, stranded
  scenarios, durability order.
- [x] M1-M6. Authority owner, export per account, notice on `ON_START`, gate catches `Error`, payload bytes
  zeroed, explicit open gate.
- [x] AVD: two packages, debug-key-only NEW refused, NEW before OLD 1.1.1, moved screen.
  Results (tablet AVD, API 33): OLD 1.1.0 with data, then NEW gives `OLD_OUTDATED` and the update notice;
  NEW used (Leo, one épingle); OLD updated to 1.1.1 grants `HANDOFF` to NEW, then `IMPORTED` merged (3
  Profils, 2 épingles, the Progression, TF1+ connected). OLD shows the Moved screen; « Ouvrir » opens NEW;
  « Désinstaller celle-ci » opens the system dialog; after it, NEW's notice goes at the next start, same
  process. A NEW signed with the debug key alone still gets `HANDOFF` (the lineage) but the provider refuses
  it, and OLD stays usable. NEW first with no OLD gives `OLD_MISSING`; OLD 1.1.1 installed afterwards
  grants `HANDOFF` and the next NEW launch imports.
