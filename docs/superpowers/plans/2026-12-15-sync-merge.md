# Sync merge engine (1.1.1, PR D) — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:test-driven-development. Steps use checkbox (`- [ ]`) syntax.

**Goal:** the Synchro (« Synchro », glossary: `Sync`) gets a pure merge engine and its Room glue. One versioned
document per Google account holds every Profile of the household, split by Profile; the engine merges this device's
rows with the remote document (last write wins per row on `updatedAt`, dated tombstones for deletions) and says what
to write locally and whether the remote must be rewritten. No network, no OAuth, no Drive, no UI: the transport PR
moves the bytes to and from `appDataFolder` and calls the API below.

**Source:** ROADMAP « Synchro (1.1.1) », ADR 0003, CONTEXT.md (Profil = `Profile`, Progression = `Progress`,
Synchro = `Sync`), owner decisions of 2026-12-15 (not reopened here). Schema v8 from PR B (`profiles`,
`profile_settings`, `progress`, `favorites`, `up_next_dismissals`, all with `updatedAt` and `deletedAt` traces).

**Tech stack:** Kotlin 1.8.10, kotlinx.serialization 1.5.0, Room 2.5.1, coroutines 1.6.4, JUnit4 + Truth,
Robolectric (Room tests).

## Global constraints

- Code, comments, tests, commits in English; conventional commits ending with
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Zero network in unit tests; fixtures under `app/src/test/resources/sync/`.
- No schema change (v8 stays), no ROADMAP / PRD / ADR edit, no UI.
- Never in the document: broadcaster credentials, max quality, Downloads, catalogue cache, Santé, and the current
  Profile of a device (`profiles` SharedPreferences).
- Gate: `./gradlew --no-daemon testDebugUnitTest assembleDebug`.

## Document (format 1)

```json
{ "format": 1,
  "profiles": [ { "id": "foyer", "name": "Foyer", "colorIndex": 2, "createdAt": 0, "updatedAt": 0, "deletedAt": null,
    "settings": { "subtitlesOn": true, "subtitleKind": "FRENCH", "subtitleSize": "LARGE",
                  "subtitleBackground": "SEMI", "audio": null, "updatedAt": 0 },
    "progress":   [ { "episodeId", "positionSeconds", "durationSeconds", "updatedAt", "showId", "showTitle",
                      "episodeTitle", "thumbnailUrl", "deletedAt" } ],
    "favorites":  [ { "showId", "addedAt", "updatedAt", "deletedAt" } ],
    "dismissals": [ { "showId", "episodeId", "updatedAt", "deletedAt" } ] } ] }
```

Rows carry no `profileId`: the enclosing Profile gives it. Encoded canonically (Profiles by id, rows by key,
defaults written) so the same content always gives the same bytes.

## Decisions taken in this plan

| Topic | Decision |
|---|---|
| Reading | `SyncCodec.decode(text)` returns `Decoded.Ok`, `Decoded.TooNew(format)` (format above 1: refused, never overwritten) or `Decoded.Unreadable(reason)` (not JSON, no format, bad shape: refused too, never overwritten). The format is read before the body, so a format-2 body of any shape is `TooNew`. Unknown fields are ignored. |
| Row keys | Profile: `id`; settings: `profileId`; Progress: `(profileId, episodeId)`; favorites and dismissals: `(profileId, showId)`. |
| Winner | Greater `updatedAt`. Tie: the tombstone wins, then the greater canonical JSON of the row (string order), so every device picks the same row. Profiles compare on their own fields only (not their rows). Duplicates inside one document go through the same rule. |
| Profile tombstone | A merged Profile with `deletedAt` keeps no settings and no rows. A later edit of the Profile itself (rename) beats an older tombstone; rows only follow their Profile. |
| Garbage collection | Before merging, both sides drop tombstones (rows and Profiles) whose `deletedAt` is more than 180 days before `now` (passed in, injectable clock). Trade-off, documented in code: a device offline for longer than that still holds the live row and brings it back at its next Sync. |
| Result | `MergeResult(merged, changes, rewriteRemote)`: `changes` is the diff local → merged per table, each change carrying the row it replaces (`before`) and the row to write (`after`, null = remove); `rewriteRemote` is `remote == null || merged != canonical(remote)`. |
| More than 5 live Profiles | Kept: the limit is a creation rule only (ProfileRepository). |
| No Profile left live | Possible after a merge; `ProfileRepository` creates « Foyer » as on a fresh install (that new row then syncs). |
| Rows without a Profile row | Not exported (snapshot skips them). |
| Applying | `RoomSyncStore.apply(changes)`: one Room transaction, rows written with their exact `updatedAt` / `deletedAt` (raw REPLACE, no clock); a change is skipped when the stored row is no longer its `before` (a local write landed since the snapshot: it wins and goes out at the next Sync). Then the listeners run: `ProfileRepository.reload()` (rename, remote deletion of the current Profile → falls back like a local delete and remembers the new one), `ProfileSettingsStore.reload()` (the live StateFlow follows unless a local change is still being written), `CatalogStore.syncApplied()` (ticks `updates`). |
| Entry point | `Syncer(store, clock).sync(remoteText: String?)` (mutex, one Sync at a time) → `SyncOutcome.Merged(upload: String?, changes)` (`upload` null when the remote already holds the merged document), `RemoteTooNew(format)` or `RemoteUnreadable(reason)` (nothing applied, nothing to upload). |

## Files

- Create `app/src/main/java/com/replaybox/core/sync/SyncDocument.kt` — serializable model + `SyncCodec`.
- Create `app/src/main/java/com/replaybox/core/sync/SyncMerge.kt` — pure merge, GC, `MergeResult`, `LocalChanges`.
- Create `app/src/main/java/com/replaybox/core/sync/SyncRows.kt` — document ↔ entities mapping.
- Create `app/src/main/java/com/replaybox/core/sync/SyncStore.kt` — `SyncStore` seam, `RoomSyncStore`, `Syncer`.
- Modify `RoomCatalogDao.kt` (`RoomRawDao`: all-rows-with-tombstones queries, single-row reads, row deletes).
- Modify `ProfileRepository.kt` (`reload()`), `ProfileSettingsStore.kt` (`reload()`), `CatalogStore.kt`
  (`syncApplied()`), `ReplayboxApplication.kt` (`sync: Syncer`, not started by anything yet).
- Tests: `core/sync/SyncCodecTest`, `SyncMergeTest` (fixtures, both orders), `SyncConvergenceTest` (property),
  `RoomSyncStoreTest` (Robolectric), `SyncerTest`; additions to `ProfileRepositoryTest`, `ProfileSettingsStoreTest`.
- Fixtures `app/src/test/resources/sync/`: `conflict/`, `delete-vs-edit/`, `profile-deleted/`, `first-connection/`,
  `many-profiles/`, `equal-timestamps/`, `tombstone-gc/` (each `box.json` + `phone.json`), `unknown-fields.json`,
  `newer-format.json`, `unreadable.json`.

## Tasks

- [x] 1. Document model and codec (TDD: unknown fields, newer format, unreadable, canonical round-trip).
- [x] 2. Merge engine on fixtures: conflicts both orders, deletions vs later edits both ways, Profile deleted while
  its rows changed, first connection (two « Foyer », same-name extra Profiles), more than 5 Profiles, equal
  timestamps, GC (with the resurrection trade-off), local changes and `rewriteRemote`.
- [x] 3. Convergence property: for every fixture pair and random documents, `merge(a,b).merged ==
  merge(b,a).merged`, merging the result again with either side is a no-op (no changes, no rewrite).
- [x] 4. Room glue: DAO queries, `RoomSyncStore.snapshot/apply` (Robolectric: tombstones and deleted Profiles in the
  snapshot, exact timestamps, no clock bump, skipped stale change, round trip into a second database, listeners run).
- [x] 5. Listeners: `ProfileRepository.reload()` (remote rename, remote deletion of the current Profile),
  `ProfileSettingsStore.reload()`, `CatalogStore.syncApplied()`, `Syncer` and the app wiring.
- [x] 6. Gate green, push, PR against `main` (not merged).
