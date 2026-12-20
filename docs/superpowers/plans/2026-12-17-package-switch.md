# Package switch release 1.1.2 (com.replaybox → io.github.ouro84.replaybox)

Decisions: grilling of 2026-12-17 (Q1–Q11), summarised below. The local handoff itself is already in
main (PR #92, SPEC « Transfert local »). Nothing here tags or publishes: the release needs Arnaud's
explicit go.

Vocabulary: OLD = `com.replaybox` (frozen at 1.1.1 on devices: its payload, Moved screen and texts
can no longer change), NEW = `io.github.ouro84.replaybox`.

## How users move

OLD 1.1.1's updater reads `releases/latest`, takes the first asset ending in `-release.apk` when the
tag is newer than 1.1.1, and fires `ACTION_VIEW` on it. The 1.1.2 `-release.apk` is NEW: the system
installs it beside OLD. NEW imports OLD's data on first launch; OLD then only shows « Replaybox a
déménagé », whose button uninstalls it.

## PR A — `chore/package-switch` (build, release script, docs)

1. `app/build.gradle.kts`: default `replaybox.applicationId` becomes `io.github.ouro84.replaybox`;
   `-Preplaybox.applicationId=com.replaybox` still builds OLD with the handoff export side (emergency
   patch only). Update the comments that say OLD is the default.
2. `gradle.properties`: `replaybox.version=1.1.2`.
3. `scripts/release.ps1`:
   - after the build, read each APK's package with `aapt2 dump badging` (or `aapt`) from the SDK's
     build-tools and fail unless it is `io.github.ouro84.replaybox` (unless an explicit
     `-LegacyPackage` switch is passed, which expects `com.replaybox`; keep it simple);
   - new `-NotesFile <path>`: when given, `gh release create … --notes-file <path>` plus the generated
     notes (`--generate-notes` and `--notes-file` combine: the file goes first). Without it, unchanged.
   - Update the synopsis comment.
4. Docs: README (install, `adb shell monkey -p io.github.ouro84.replaybox …`, any `com.replaybox`
   path), `docs/setup/google-sync.md` (both Android clients, NEW the one in use from 1.1.2), SPEC:
   « Releases » (assets are NEW from 1.1.2, `release.ps1` package check, `-NotesFile`), « Transfert
   local » (NEW is the default build from 1.1.2; handoff export, Moved screen and import stay in the
   code until 2.0), « Auto-update » (FileProvider authority `<applicationId>.updates`). Keep SPEC
   l.10 (namespace `com.replaybox.*` stays).
5. ROADMAP: new section « Bascule vers io.github.ouro84.replaybox (1.1.2) » after the 1.1.1 one, boxes
   for: package switch release, OLD → NEW via the updater, NEW fallback for OLD < 1.1.1, Sync reconnect
   notice. Left unticked (ticked after device checks).
6. Commit this plan file too.
7. Check the gh-pages branch (`git show origin/gh-pages:<file>`): if a page names `com.replaybox` or
   an install command, report it (do not push gh-pages; Claude opens that PR separately).

Gate: `./gradlew --no-daemon testDebugUnitTest assembleDebug assembleRelease` green; the merged
manifest check task runs for NEW by default; also `-Preplaybox.applicationId=com.replaybox
assembleDebug` still passes its own check. `release.ps1 -DryRun` passes on the branch? It refuses
nothing in dry run except the build: run it and report.

## PR B — `feat/new-package-notices` (NEW only, UI via impeccable within DESIGN.md/PRODUCT.md)

1. **OLD older than 1.1.1 (Q5).** In NEW, when the handoff is owed and OLD has no export
   (`HandoffNotice.UPDATE_OLD`, i.e. outcome `OLD_OUTDATED`), offer to update OLD:
   - fetch `GET /repos/ouro84/replaybox/releases/tags/v1.1.1` (measure it once with curl and save a
     fixture; the asset rules are those of `GitHubReleaseParser`), download its `-release.apk` into
     `cacheDir/updates/` with the existing `AppUpdater` machinery (a second instance, own directory,
     `current` = OLD's installed versionName read from PackageManager), size-checked, silent on
     failure;
   - Home shows a focusable chip like the update chip, « Mettre à jour l'ancienne Replaybox » +
     « Installer », which calls `UpdateInstaller.install` (the system installer updates OLD in place:
     same signers). The UPDATE_OLD status notice stays or is merged into it: designer's call within
     DESIGN.md « Status line and chips ».
   - Only in NEW, only while the outcome is UPDATE_OLD; once OLD is 1.1.1+, the next NEW start
     imports (pending mark kept) and the chip is gone; purge the download then.
   - Never touches OLD when it is already 1.1.1+.
2. **Sync reconnect (Q6).** In NEW, after a completed handoff (`imported_at` set) while Sync is not
   signed in: Home banner « Reconnecte la Synchro » (DESIGN.md « Sync notice » style, non-focusable,
   copy points to Paramètres > Synchronisation). Gone as soon as Sync is signed in; never again on
   this device afterwards (persist a flag once signed in after the handoff). Not shown in OLD, not
   shown on a NEW install without handoff.
3. Strings in `values/strings.xml` (French), DESIGN.md updated for both, SPEC « Transfert local »
   updated (interface part).
4. Tests: pure decision functions unit-tested (when each notice/chip shows), release-tag parsing on
   the new fixture, AppUpdater reuse for the legacy APK with a fake source. Zero network.

Gate: `./gradlew --no-daemon testDebugUnitTest assembleDebug` green (NEW default build, rebase on
PR A if it is merged first; otherwise build with `-Preplaybox.applicationId=io.github.ouro84.replaybox`).
Screenshots on the AVD or emulator for the two Home states if it renders; otherwise mark « non
vérifié à l'écran » (device pass done by Claude).

## PR C — `fix/sync-followups` (Q7)

1. Two Syncs ~1 s apart right after a reconnect (seen on the box 2026-12-17): find why (likely the
   sign-in trigger plus the FOREGROUND/stale trigger when the picker returns) and coalesce to one.
   Unit test on the orchestrator with fakes.
2. Paramètres > Synchronisation header reads « Compte Google connecté » without the email after the
   first sign-in, « Compte : <email> » after a reconnect: show the email in both cases (find where the
   first sign-in loses it). Unit test.

Gate: `./gradlew --no-daemon testDebugUnitTest assembleDebug` green.

## Device pass (Claude, after A+B+C merged)

Box (TV kept off: `hdmi_control_enabled=0`; Replaybox in front before every key):
1. Backup (Q10): manual « Synchroniser maintenant » on OLD; install OLD 1.1.1 debug in place, pull
   `databases/` + `shared_prefs/` with run-as to a dated folder outside the repo, md5; reinstall OLD
   1.1.1 release.
2. Install NEW 1.1.2 release-signed (main build) beside OLD. Launch NEW: TF1+ and M6+ accounts kept
   (no secret displayed), Profils and Progression present, handoff note, « Reconnecte la Synchro »,
   sign in, Sync applies, notice gone.
3. OLD in front: « Replaybox a déménagé »; « Ouvrir la nouvelle Replaybox »; « Désinstaller
   celle-ci » → system confirmation → OLD gone; NEW note gone.
Pixel: same 2–3 (manual Sync first, no global setting changed).
Not reproducible without publishing: OLD's updater downloading the real 1.1.2 asset.
