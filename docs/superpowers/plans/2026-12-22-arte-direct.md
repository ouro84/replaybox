# Arte et Direct (1.2.0)

Issues #89 and #90. Decisions: grillings of 2026-12-15 and 2026-12-21/22 (Q1–Q21), written down in
`ROADMAP.md` « Arte et Direct (1.2.0) ». API facts: `SPEC.md` « Direct » and « Provider Arte ». Nothing
here tags or publishes: the release needs Arnaud's explicit go. The box is touched only with his OK,
asked each time.

> For agentic workers: one PR per section, one worktree per PR, TDD, `superpowers:executing-plans`
> inside a PR. UI goes through `impeccable` and stays within `DESIGN.md` / `PRODUCT.md`.

## Constraints

- Glossary terms (`CONTEXT.md`), French UI strings in `values/strings.xml`, everything else in English.
- Zero network in unit tests; a new Provider behaviour has a fixture (`app/src/test/resources/fixtures`).
- compileSdk 33, Media3 1.1.1, Kotlin 1.8.10: no dependency upgrade.
- Live writes no Progress, no watched mark, no « À suivre », no Sync row.
- ADRs are not edited. Reading the current programme live is an accepted exception to ADR 0002.
- Nothing signed (URL, token), no e-mail, UID or device id in logs, fixtures or captures.
- Replay behaviour of TF1+, France TV, M6+, Profiles and Sync does not change.

## Review focus

1. Box clock wrong by minutes: current programme and « Recommencer » follow the stream's own clock when
   it has one, and playback still starts (no `UTCTiming` on France TV and LCI).
2. Zapping ten times quickly: one Flux resolved, one player alive, never a late answer of an earlier
   Chaîne taking over.
3. Pause longer than the window (`BehindLiveWindowException`): resumes at the oldest point.
4. Arte HLS re-prepared after 10 min: a new signature, never the expired master URL.
5. An Arte programme not yet available: the clip served under its id never plays as the Épisode.

## Shared interfaces (PR 3 defines them, the others consume)

```kotlin
// core.model
@JvmInline value class LiveChannelId(val value: String)          // "france-2", "arte", "lci", "tf1", "m6"
data class LiveProgramme(val title: String, val subtitle: String?, val startAt: Long, val endAt: Long, val imageUrl: String?)
data class LiveChannel(val id: LiveChannelId, val name: String, val number: Int, val logoUrl: String?, val now: LiveProgramme?)

// provider.api
interface LiveSource {
    val groupId: String                                          // ProviderGroups id
    suspend fun liveChannels(): List<LiveChannel>                // playable ones only, current programme included
    suspend fun liveStream(channel: LiveChannelId): Stream
}
```

`LiveCatalog` (core.data) merges every source by TNT number: `val channels: StateFlow<List<LiveChannel>>`,
`suspend fun refresh()`, `suspend fun stream(id: LiveChannelId): Stream`, `fun next(id, step): LiveChannel`
(loops). A failing source keeps its last known Chaînes with `now = null`. The Chaîne list (id, name,
number, logo) is kept on disk so the row shows at once; a programme past its `endAt` is never shown.
Refresh: on Home start and on the « Direct » screen, at the earliest programme end, never more than once
a minute.

## PR 1: `docs/arte-direct-decisions`

This plan, ROADMAP, PRD, CONTEXT, SPEC, pruned fixtures.

## PR 2: spike TF1/M6 with an account (code never merged)

Throwaway debug build on the Pixel, then on the box with Arnaud's OK. Keeps a Provider when, on the box,
it plays 30 min without a cut, survives a short pause and zaps; SD is enough. Result written in SPEC
« Direct TF1+ » and « Direct M6+ ».

## PR 3: `feat/live-source`

1. The interfaces above and `LiveCatalog`.
2. `FtvLiveSource`: parse `generic/directs` (`channel` or `partner` `si_id`, never the item's own), keep
   the seven Chaînes of SPEC, resolve through k7 + hdfauth (reuse `FtvHttp`).
3. `Tf1LiveSource`: `LiveContainerDocument`, LCI without an account; TF1 account Chaînes stay out until
   PR 9. LCI's `delivery.code` 403 is a `StreamResolutionException`.
4. Live Santé recorded per Chaîne in `LocalHealthStore` under a new `Kind.LIVE`, apart from the replay
   catalogue and stream outcomes (the Provider badge does not change).
5. Tests: `FtvLiveSourceTest`, `Tf1LiveSourceTest`, `LiveCatalogTest` (order, loop, failing source,
   ended programme, partner ids, empty TF1 title falls back to `programLabel`).

## PR 4: `feat/live-player` (after PR 3)

1. Extract track selection and Options from `PlayerScreen` into a shared holder, no replay change
   (existing tests stay green, keys and focus identical).
2. `LivePlayerScreen` + `LivePlayerModel` (pure rules, unit-tested): `LiveKeys` (hidden: Up/Down/CH± zap,
   OK pauses and shows controls, Left −10 s and shows controls, MENU Options; shown: Up/Down navigate,
   CH± zap), `ZapDebounce` (banner at once, Flux after 700 ms without a key), `LiveWindow` (behind live,
   oldest point, « Recommencer » available when `startAt` is inside the window).
3. Live offset target 15 s, playback speed pinned to 1× (no catch-up speed).
4. Leaving the app stops and releases; coming back prepares the same Chaîne at live. A new preparation
   always resolves a new signed URL.
5. Banner: TNT number, name, logo, programme, times, progress bar. Phone: vertical swipe zaps.
6. « Flux indisponible » panel keeps zapping available.
7. Subtitles in live: role `caption`, `qsm` and `qfr` are « sourds et malentendants »; the Profile's
   choices are read, never written by an automatic fallback.

## PR 5: `feat/live-home` (after PR 3, alongside PR 4)

1. « En direct » row under « À suivre », hidden when empty; « Direct » screen; « Direct » entry in the
   rail (`RailDestination.LIVE`), under Accueil.
2. Last Chaîne per Profile, device only (never in `SyncDocument`), removed with its Profile; focus goes
   back to it on the row and on the screen.
3. Inserting the row never moves the viewer's focus (`returnToTopOnInsert`, `restoredRailTop`).
4. DESIGN.md: card, screen, banner, focus checklist entries.

## PR 6: `feat/live-probe` (after PR 3)

1. Probes: France TV to the signed URL, LCI to the manifest, TF1 and M6 that the API still lists the
   Chaîne. One result per Chaîne, in a new `live` array of `healthcheck.json` beside `providers` (1.1.2
   ignores it). A live KO opens or updates the same alert issue and never marks a Provider KO.
2. App: read the status in the background at startup; `LiveVisibility.hidden(ci, lastLocalSuccess, now)`:
   true only when the CI result is KO, less than 48 h old, and newer than the last local success.

## PR 7: `feat/arte-provider` (independent of PR 3–6)

1. `ArteHttp`, `ArteParsers`, `ArteProvider`, ids `arte:<programId>`; routing in `Providers`, group in
   `ProviderGroups`, nightly probe, `Genre.CONCERTS_AND_SHOWS` (« Concerts & Spectacles »).
2. `shows()`: first pages of each category (about 30 requests in all, at most 4 at a time), kept 12 h.
   Never a full crawl. An Épisode of a collection is not listed as a Programme: its parent is, found
   through the listing itself, else `programs/<id>`.
3. `search()` is remote. `stream()` rejects the clip, the expired and the geoblocked programme with their
   own French message; outside the 16+ slot: « Disponible de 22 h à 6 h ».
4. Every exhaustive `when` on `Genre`, Sync and Room converters checked for the new value; a Sync file
   holding an unknown Genre must not break 1.1.2.

## PR 8: `feat/arte-tracks` (after PR 7)

1. `TrackRef` gains `forced`, `hearingImpaired`, `speechBoost` from role and selection flags.
2. Subtitles on: French full, else hearing impaired. Off: the forced track of the audio language alone.
   Forced never listed in Options; « confort audio » never listed.
3. Same rules checked on TF1+, France TV and M6+ fixtures: no change there.
4. Paramètres > Arte page (Santé, no account).

## PR 9 and 10: `feat/live-tf1`, `feat/live-m6` (only if the spike is good)

Account Chaînes listed only while the account is stored; M6 through the `live` upfront token.

## Verification before the release

Pixel (and AVD if useful) per PR, then one full box pass with Arnaud's OK (`hdmi_control_enabled` at 0
first, foreground checked before every key): ROADMAP « Critère », 30 min of live, zapping, pause and
rewind, nothing in Progress/Sync, no regression on TF1+/M6+/France TV replay, Profiles and Sync. Then
`replaybox.version`, release notes through /humanizer, and stop: Arnaud's go is needed to tag.
