# Profile data and Room migration v7 → v8 (1.1.0, PR B) — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:test-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Profiles (« Profil », glossary) exist in the data layer: today's data becomes the « Foyer » Profile (fixed id
`foyer`), Progress, pins (favorites) and « À suivre » dismissals belong to a Profile, subtitles and audio settings are per
Profile, and every per-Profile row carries `updatedAt` plus a dated deletion trace (`deletedAt`) for the 1.1.1 Sync.
No UI: the app looks and behaves exactly as today with its single « Foyer ». PR C builds the screens on this API.

**Source:** ROADMAP « Profils (1.1.0) », ADR 0002 / 0003, CONTEXT.md (Profil = `Profile`, Progression = `Progress`,
Synchro = `Sync`), owner decisions of 2026-12-15 (not reopened here).

**Tech stack:** Kotlin 1.8.10, Room 2.5.1 (kapt), coroutines 1.6.4, JUnit4 + Truth, Robolectric + room-testing (new,
test only).

## Global constraints

- Code, comments, tests, commits in English; conventional commits ending with
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Zero network in unit tests; behaviour tested on stores/repositories through seams (in-memory fakes), the migration
  through `MigrationTestHelper` under Robolectric.
- `app/build.gradle.kts`: only the dependencies, `testOptions`, kapt (and the test assets source dir the migration
  helper needs) change; the signing config and `scripts/release.ps1` belong to another PR.
- No ROADMAP / PRD / ADR edit.
- Device-wide (untouched): catalogue cache, Index, Santé, credentials, max quality (`playback` prefs `max_height`).
- Gate: `JAVA_HOME="C:/Program Files/Android/Android Studio/jre" ./gradlew --no-daemon testDebugUnitTest assembleDebug`.

## Schema v8

| Table | Key | Columns |
|---|---|---|
| `profiles` | `id` | `name`, `colorIndex` (0..4), `createdAt`, `updatedAt`, `deletedAt` (null = live) |
| `profile_settings` | `profileId` | `subtitlesOn`, `subtitleKind`, `subtitleSize`, `subtitleBackground`, `audio` (null), `updatedAt` |
| `progress` | `(profileId, episodeId)` | as v7 + `profileId`, `deletedAt`; indices `(profileId, showId)`, `(profileId, updatedAt)` |
| `favorites` | `(profileId, showId)` | `addedAt`, `updatedAt` (= `addedAt` after migration), `deletedAt` |
| `up_next_dismissals` | `(profileId, showId)` | `episodeId`, `updatedAt` (= migration time), `deletedAt` |

`MIGRATION_7_8` creates `profiles` / `profile_settings`, inserts `foyer` (name « Foyer » from the constant
`Profiles.DEFAULT_NAME`: a stored, renamable value, not a UI label, so it does not come from `strings.xml`; colour random in
0..4), then rebuilds each per-Profile table once (create `_new`, `INSERT … SELECT 'foyer', …`, drop, rename, indices).
Nothing is lost. Fresh installs (created at v8) get « Foyer » from `ProfileRepository.load()` when no live Profile exists.

## Decisions taken in this plan

| Topic | Decision |
|---|---|
| Soft delete | Unpin, « Marquer comme non vu », « Retirer d'À suivre » (Progress part) set `deletedAt` and bump `updatedAt`; an upsert (REPLACE) clears `deletedAt`; every read filters `deletedAt IS NULL`. |
| Profile deletion | `profiles.deletedAt` tombstone + `updatedAt`; its Progress, favorites, dismissals and settings are hard-deleted locally in the same transaction. |
| DAO shape | Per-Profile `CatalogDao` methods take `profileId` first; writes that soft-delete take the instant `at` from the store's clock. `ProgressEntity` carries its `profileId`. |
| Current Profile in `CatalogStore` | Constructor lambda `currentProfileId: suspend () -> String` (default `"foyer"`, production `profiles::currentId`, which waits for the first load). |
| Profile switch → UI | `ReplayboxApplication` collects `ProfileRepository.currentProfile` and calls `CatalogStore.profileSwitched()`, which ticks `updates` so every screen keyed on it reloads. |
| Rule failures | `ProfileRepository` returns a sealed `ProfileResult` (`Done`, `InvalidName`, `LimitReached`, `LastProfile`, `Unknown`) so PR C can word each refusal. |
| Name rule | Trimmed, 1..20 characters (code points). |
| Current Profile per device | SharedPreferences `profiles` key `current` (never synced); fallback `foyer`, then the first live Profile by `createdAt`. |
| Per-Profile settings | `ProfileSettingsStore` holds the current Profile's settings in a `StateFlow` (Room reads are off the main thread; `PlaybackPreferenceStore.load()` stays synchronous), reloads on switch, persists writes on the app scope (latest write wins). `SubtitleStyleStore.style` is derived from it, so the player and Paramètres follow a switch live. |
| Legacy import | `LegacySettingsImport.run()` once at startup (flag `legacy_settings_imported` in the `profiles` prefs): copies `playback`/`audio`, `subtitles_on`, `subtitle_kind` and `subtitles`/`size`, `background` into « foyer » settings when any key exists, then removes them (keeps `max_height`). Fresh installs keep the defaults (Grand + semi-opaque, subtitles on, FRENCH). |
| Test assets | `room.schemaLocation = app/schemas`; the schemas are added to the test assets so `MigrationTestHelper` finds them; schema JSONs committed. |

## Files

- Create `app/schemas/com.replaybox.core.data.ReplayboxDatabase/{7,8}.json` (generated by kapt).
- Create `core/profile/Profile.kt` (`Profile`, `Profiles` constants, `ProfileResult`), `core/profile/ProfileDao.kt`
  (seam), `core/profile/ProfileRepository.kt`, `core/profile/ProfileSelection.kt` (seam + SharedPreferences impl).
- Modify `core/data/CatalogEntities.kt` (new entities, keys, indices), `core/data/ReplayboxDatabase.kt` (v8,
  `MIGRATION_7_8`, `exportSchema = true`), `core/data/CatalogDao.kt`, `core/data/RoomCatalogDao.kt` (+ `RoomProfileDao`),
  `core/data/CatalogStore.kt` (profile id everywhere, soft delete, `profileSwitched()`).
- Create `app/profile/ProfileSettings.kt`, `app/profile/ProfileSettingsStore.kt`, `app/profile/LegacySettingsImport.kt`.
- Modify `app/ui/PlaybackPreferences.kt` (`ProfilePlaybackPreferenceStore`: max height device-wide, the rest per
  Profile), `app/ui/SubtitleStyle.kt` (`ProfileSubtitleStyleStore`), `app/ReplayboxApplication.kt` (wiring, migration
  registration, startup order).
- Tests in `app/src/test/java/com/replaybox/`: `core/data/MigrationTest.kt` (Robolectric), `core/profile/ProfileRepositoryTest.kt`,
  `core/data/ProfileIsolationTest.kt`, `core/data/SoftDeleteTest.kt`, `app/profile/ProfileSettingsStoreTest.kt`,
  `app/profile/LegacySettingsImportTest.kt` (Robolectric, real SharedPreferences); `FakeCatalogDao` / new
  `FakeProfileDao` mirror the Room semantics.

## Tasks

- [x] **1. Export the v7 schema.** `exportSchema = true`, kapt `room.schemaLocation`, build, commit `7.json` alone.
- [x] **2. Test infrastructure.** Robolectric (4.10.3, `sdk = 33` in `robolectric.properties`, JDK 11), room-testing
  2.5.1, androidx.test core/junit/runner, `unitTests.isIncludeAndroidResources = true`, schemas as test assets. A smoke
  test opens the v7 schema with `MigrationTestHelper`.
- [x] **3. Migration v7 → v8 (red, then green).** `MigrationTest`: seed v7 progress (with and without Programme
  context), favorites, dismissals; migrate; assert every row belongs to `foyer`, `updatedAt` / `deletedAt` correct, the
  profile row exists with colour in 0..4; full chain 1 → 8 from a v1 database built from the v1 DDL. Then entities,
  `MIGRATION_7_8`, `8.json`.
- [x] **4. Per-Profile `CatalogDao` + soft delete.** Tests: two Profiles never see each other's Progress, pins,
  dismissals (`CatalogStore` with a switching profile id); unpin / « non vu » / « Retirer d'À suivre » leave dated traces
  and are hidden from reads; re-pin clears the trace. Then DAO, fake, Room, `CatalogStore`.
- [x] **5. `ProfileRepository`.** Tests: load creates « Foyer » on an empty database; fallback order of the current
  Profile; create (limit 5, colour 0..4, name rule), rename, delete (tombstone, rows gone, never the last, switching away
  from the current), switch persists per device. Then the code.
- [x] **6. Per-Profile settings.** Tests: defaults; a write persists to the current Profile; a switch swaps the
  subtitle `StateFlow` and the preferences; max height stays device-wide. Legacy import: copies then removes keys, keeps
  `max_height`, runs once, nothing on a fresh install. Then the code.
- [x] **7. Wiring.** `ReplayboxApplication`: migration 7→8, `ProfileRepository`, `CatalogStore(currentProfileId)`,
  settings stores, startup order (load → import → settings), `profileSwitched()` on switch.
- [x] **8. Gate + AVD upgrade check** (1.0.1 debug APK → this build, DB at v8, rows moved to `foyer`), then PR.
