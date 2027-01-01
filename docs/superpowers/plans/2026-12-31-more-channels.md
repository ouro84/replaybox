# Plus de Chaînes (#116, 1.6.0) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Status:** approved by Arnaud on 2026-12-31, the points « Set here » included. PR 5 to 7 are gates, not tasks: their endpoints are not measured yet, and each gets its own addendum to this plan once they are.

**Goal:** TV5MONDE, France 24, the viewer's France 3 region, a La 1ère territory and RMC/BFM in Direct, with the replay of the region, of the territory, of RMC+ and of TV5MONDE+.

**Architecture:** the first four broadcasters go through the France TV chain the app already has (`generic/directs`, k7, hdfauth): two are new `FtvLive.Known` entries, the regions and territories are a static table filtered by a per-Profile choice. That choice lives in a new Room table and is its own unit in the Sync file. RMC+ and TV5MONDE+ are new Providers with their own group.

**Tech Stack:** Kotlin, Compose for TV, Media3 1.9.5, Room, kotlinx.serialization, OkHttp; JUnit, Truth, Robolectric; node for the CI status script.

**Spec:** issue #116, `ROADMAP.md` « Plus de Chaînes (1.6.0) », `PRD.md` Provider criteria, `SPEC.md` « Direct », and the decisions below.

## Decisions (grilling of 2026-12-31)

| Subject | Rule |
|---|---|
| Out | CNews, CStar, T18: their only open official live is on Dailymotion, whose stream URL is reserved. |
| Scope | Direct and replay, except France 24 (Direct alone: no replay found in the France TV API, and its site bars AI assistants). |
| Numbers | TV5MONDE 26, France 24 27, region 28, territory 29. They are Replaybox's own, not TNT numbers. BFM TV 13, RMC Story 23, RMC Découverte 24, RMC Life 25 are TNT's. |
| France 3 region | One more card right after France 3. Key 3 still opens the national Chaîne. |
| Choice | Two separate settings, « Ma région » (24 France 3 antennas and NoA) and « Mon territoire » (9 La 1ère), both « Aucune » / « Aucun » at first. |
| Whose | Per Profil, with the Sync. Room goes from version 8 to 9 (accepted). |
| Regional replay | The chosen region and territory only. In Genres and Search; no new Home rail. |
| RMC/BFM Direct | Mandatory if it meets the PRD criteria. Otherwise it leaves and 1.6.0 ships without it. |
| RMC+ and TV5MONDE+ replay | 1.6.0 waits for both. Arnaud provides the measures that robots.txt keeps from Claude. |
| Order | TV5MONDE, France 24, France 3 regions, La 1ère, RMC/BFM Direct, RMC+ replay, TV5MONDE+ replay. |

**Set here, confirmed with the plan:**

1. **A new Room table rather than two columns in `profile_settings`.** `profile_settings` is merged as one unit. A device still on 1.5.0 writes the Sync file without the region, and on equal dates the merge keeps the greater encoded row, where `null` beats a quoted name: the region would be erased for good. As its own dated unit it comes back at the next Sync of a 1.6.0 device. Still version 9, still additive.
2. A territory that France TV refuses today (seven of nine) stays selectable: its replay works, and its card shows only when k7 accepts it.
3. A pinned or started regional Programme shows in Favoris and « À suivre » like any other. Home's Genre rails leave regional Programmes out.
4. A Programme that a national listing also holds stays with its national Chaîne (`shows` has one row per id).
5. If TV5MONDE+ or RMC+ replay fails the PRD criteria, it leaves the milestone, as RMC/BFM Direct does.

## Global Constraints

- minSdk 26, targetSdk 34. Room 8 to 9 once, in PR 3, additive only.
- No circumvention of DRM, licence, account or protection. If an account is needed, Arnaud creates it.
- Zero network in unit tests (`AGENTS.md`). Real answers as fixtures, without token, identifier or personal data.
- Tests run in the CI of a draft PR (`ci.yml`), not on the PC. Never print `gradle.properties` or `local.properties`.
- One broadcaster per PR, tests first, its nightly probe and its measures in `SPEC.md` in the same PR.
- UI: `impeccable`, `DESIGN.md`, mockups validated by Arnaud before the code. French strings in `values/strings.xml`.
- Box: nothing (adb, install, capture, reboot) before Arnaud's explicit go. HDMI-CEC stays at 0. Pixel: never airplane mode nor data off.
- `PRD.md` and `ROADMAP.md` change only on Arnaud's decision (list at the end). No merge and no release without his word.
- Claude does not fetch `rmcplus.fr/direct`, `rmcplus.fr/video`, `bfmtv.com/en-direct`, `www.france.tv`, `la1ere.franceinfo.fr`, `france24.com`, nor any `/play` page of `tv5mondeplus.com`.

## Review Focus

1. Switching Profil, or changing the region, while the old antenna is stored or listed: it leaves the row at once and never comes back from the store (Task 5).
2. A region has no programme information: today that would make `keepFresh` ask France TV every minute for as long as the screen is on (Task 4).
3. A Sync with a device on 1.5.0: the region survives, and the two devices stop writing (Task 3).
4. France TV refuses a territory one day and serves it the next, as measured for Mayotte: the card follows, and typing 29 says why rather than « Flux indisponible » (Task 7).
5. A regional page lists national Programmes (up to 24 of 41 for Paris): they do not leave Home (Task 6).

---

## PR 1: TV5MONDE in Direct (`feat/116-tv5monde`)

### Task 1: TV5MONDE

**Files:** Modify `provider/francetv/FtvLiveSource.kt` (`FtvLive.CHANNELS`), `SPEC.md`. Test `provider/francetv/FtvLiveSourceTest.kt`, `core/data/LiveCatalogTest.kt`, `app/src/healthCheck/.../LiveProbesTest.kt`. Fixture `ftv_k7_live_tv5monde.json` (recorded).

**Interfaces:** Produces `Known(LiveChannelId("tv5monde"), "TV5MONDE", 26, "c2b61cd9-4923-44e9-820b-b7365734d507")`.

- [ ] **Step 1: failing tests.** In `FtvLiveSourceTest`, rename the first test to ``lists the Chaines with their number, thematic channels left out`` and add `Triple("tv5monde", "TV5MONDE", 26)` last. Add:

```kotlin
@Test
fun `TV5MONDE has its programme and nothing in the replay`() {
    val now = channels().single { it.id.value == "tv5monde" }.now!!
    assertThat(now.title).isNotEmpty()
    assertThat(now.replay).isNull()
}

@Test
fun `TV5MONDE is DASH, under its own id`() = blocking<Unit> {
    http.enqueue(200, "ftv_k7_live_tv5monde.json")
    http.enqueueBody(200, """{"url":"https://cdn.example/tv5monde.mpd"}""")
    assertThat(source.liveStream(LiveChannelId("tv5monde")).type).isEqualTo(StreamType.DASH)
    assertThat(http.requests[0].url.encodedPath).isEqualTo("/videos/c2b61cd9-4923-44e9-820b-b7365734d507")
}
```

- [ ] **Step 2:** `LiveSourcesTest`, the directory: 26 is « TV5MONDE ». Nothing new for `LiveDial`: L'Équipe (21) already makes 2 wait, and `LiveDialTest` covers it.
- [ ] **Step 3:** push the draft PR; CI fails on the new assertions of `FtvLiveSourceTest`.
- [ ] **Step 4:** add the entry. `LiveProbes.franceTv()` and `LiveCatalog.tntNumbers` follow from `CHANNELS`; the probe goes up to the signed URL like the others.
- [ ] **Step 5:** `SPEC.md` « Direct France TV »: DASH without DRM, 432 to 1080p, window 4 h, French audio, French subtitles, no UTCTiming, measured 2026-12-31.
- [ ] **Step 6:** CI green. Run `health-check` by hand on the branch: `live-tv5monde.json` is `ok`.

**Device check (emulator, then box on Arnaud's go):** 30 min of playback, 2 then 6, « Recommencer », subtitles, logo readable on the card.

## PR 2: France 24 in Direct (`feat/116-france-24`)

### Task 2: France 24

Same files and steps as Task 1, with `Known(LiveChannelId("france-24"), "France 24", 27, "da9e13f0-42f3-4618-9954-9f5b63e0fe1f")`, fixture `ftv_k7_live_france-24.json`, and `Triple("france-24", "France 24", 27)` last in the list test. `SPEC.md`: same Flux as TV5MONDE, window 4 h; `/apps/program/france-24_entr` answers with no Épisode, so no replay.

The milestone criterion (two new broadcasters, 30 min on the box, their nightly probe) can be met here.

## PR 3: « Ma région » and France 3 regions (`feat/116-france-3-regions`)

**Gate before any code: mockups**, box (960 x 540 dp) and mobile: Paramètres › Direct with « Ma région » and « Mon territoire » beside « Marquer comme vu »; the page that lists 25 choices; the region card after France 3 with and without a logo, and without a programme. Validated by Arnaud.

### Task 3: the choice, stored per Profil and synced

**Files:** Create `core/data/ProfileRegions.kt`. Modify `core/data/CatalogEntities.kt`, `ReplayboxDatabase.kt` (version 9, `MIGRATION_8_9`), `RoomCatalogDao.kt`, `core/profile/ProfileDao.kt`, `core/sync/{SyncDocument,SyncRows,SyncMerge,SyncStore}.kt`, `app/ReplayboxApplication.kt`, `app/schemas/…/9.json` (generated). Test `MigrationTest`, `SyncCodecTest`, `SyncMergeTest`, `RoomSyncStoreTest`, new `ProfileRegionsTest`.

**Interfaces:** Produces

```kotlin
@Entity(tableName = "profile_regions")
data class ProfileRegionEntity(@PrimaryKey val profileId: String, val region: String?, val territory: String?, val updatedAt: Long)

@Serializable
data class SyncRegion(val region: String? = null, val territory: String? = null, val updatedAt: Long)
// SyncProfile gains: val region: SyncRegion? = null. SyncCodec.FORMAT stays 1.

data class RegionChoice(val region: String? = null, val territory: String? = null) // LiveChannelId values

class ProfileRegions(dao: ProfileDao, currentProfile: StateFlow<Profile>, scope: CoroutineScope, clock: () -> Long) {
    val choice: StateFlow<RegionChoice>
    suspend fun awaitLoaded()
    fun update(transform: (RegionChoice) -> RegionChoice)
    suspend fun reload() // after a Sync
}
```

`ProfileDao` gains `suspend fun region(profileId: String): ProfileRegionEntity?` and `suspend fun putRegion(row: ProfileRegionEntity)`; `deleteProfile` also clears the row. `ProfileRegions` follows `ProfileSettingsStore`: loaded on each Profile switch, shown at once, latest change wins, an unreadable row is never overwritten.

- [ ] **Step 1: failing tests**
  - `MigrationTest` ``v8 to v9 adds the regions and keeps every row``: a v8 database with one row in `progress`, `favorites`, `profile_settings`; after 9 the three are unchanged and `profile_regions` is empty. ``every migration from v1 chains to the current schema`` targets 9.
  - `SyncCodecTest` ``a document without a region reads as no choice``, and one with a region survives encode then decode.
  - `SyncMergeTest` ``a device on 1_5_0 does not erase the region``: local has `SyncRegion("france-3-bretagne", null, 10)`, remote has the same Profile without `region` and newer settings. Merged keeps the region and the newer settings, `rewriteRemote` is true; merging again with that result gives `rewriteRemote` false.
  - `SyncMergeTest` ``the later region wins, « Aucune » included``: `SyncRegion(null, null, 20)` beats `("france-3-bretagne", null, 10)`.
  - `RoomSyncStoreTest`: a region is applied, and skipped when the row changed since the snapshot. A deleted Profile keeps no region.
  - `ProfileRegionsTest`: each Profile has its own; a switch publishes the other's; `update` writes with `clock()`.
- [ ] **Step 2:** CI red on those tests.
- [ ] **Step 3:** implement. The migration is `CREATE TABLE` alone. `newestDate()` includes the region's date.
- [ ] **Step 4:** CI green, `9.json` committed. ADR 0003's list of synced data gains the region.

### Task 4: a Chaîne with a place and without a guide

**Files:** Modify `core/model/Live.kt`, `core/data/LiveCatalog.kt`, `core/data/LiveChannelStore.kt`. Test `LiveCatalogTest`, `SharedPrefsLiveChannelStoreTest`.

**Interfaces:** Produces two fields at the end of `LiveChannel`: `val place: Int = number` (its rank in the row; the region's is 3) and `val hasGuide: Boolean = true`.

- [ ] **Step 1: failing tests**
  - ``a region sits after its national Chaine and keeps its own number``: France 3 (3), France 4 (4), region (number 28, place 3). `ids()` is `france-3, france-3-bretagne, france-4`; `next(france-3, 1)` is the region; `numbered(28)` is the region and `numbered(3)` is France 3.
  - ``a Chaine without a guide does not ask again every minute``: one Chaîne on air until +30 min and one with `hasGuide = false`; `keepFresh` makes one call in the first 29 minutes.
  - The store writes and reads `place` and `hasGuide`; a text from 1.5.0 without them reads with the defaults.
- [ ] **Step 2:** CI red, implement (`publish()` sorts by `place` then `number`; `next()` falls back on the place; `untilDue()` ignores `hasGuide = false`), CI green.

### Task 5: the antennas in Direct

**Files:** Create `provider/francetv/FtvRegions.kt`, `core/data/RegionLiveFollower.kt`. Modify `FtvLiveSource.kt`, `LiveCatalog.kt` (`tntNumbers` becomes a getter), `app/ui/LiveSources.kt`, `LiveSettingsScreen.kt`, `MainActivity.kt`, `strings.xml`, `LiveProbes.kt`. Test `FtvRegionsTest`, `FtvLiveSourceTest`, `LiveSourcesTest`, `LiveCatalogTest`, `RegionLiveFollowerTest`, `LiveProbesTest`. Fixtures: the three `*france-3-bretagne*` files (recorded).

**Interfaces:**

```kotlin
object FtvRegions {
    /** [page] is the listing slug of its replay; several antennas share one. */
    data class Antenna(val id: LiveChannelId, val name: String, val siId: String, val page: String)
    val FRANCE_3: List<Antenna>   // 25, in French alphabetical order of name
    val LA_1ERE: List<Antenna>    // filled in PR 4
    const val REGION_NUMBER = 28
    const val TERRITORY_NUMBER = 29
}
class FtvLiveSource(groupId, http, clock, choice: () -> RegionChoice = { RegionChoice() }, choiceReady: suspend () -> Unit = {})
class RegionLiveFollower(choice: StateFlow<RegionChoice>, catalog: () -> LiveCatalog, scope: CoroutineScope)
```

| id | name | k7 id | page |
|---|---|---|---|
| `france-3-alpes` | France 3 Alpes | 1746574b-ad9b-4484-883d-847cc0051460 | `france-3_auvergne-rhone-alpes` |
| `france-3-alsace` | France 3 Alsace | 5eb38bef-8cdb-40aa-b5ca-02d2c79b3055 | `france-3_grand-est` |
| `france-3-aquitaine` | France 3 Aquitaine | 892351af-cd6e-4ca9-a40b-250408d2ba8f | `france-3_nouvelle-aquitaine` |
| `france-3-auvergne` | France 3 Auvergne | 0d44f768-753a-49c3-8ff1-7d9fdeca4dc6 | `france-3_auvergne-rhone-alpes` |
| `france-3-basse-normandie` | France 3 Basse-Normandie | 6874817f-ecf4-453b-9c4c-8c72f59352de | `france-3_normandie` |
| `france-3-bourgogne` | France 3 Bourgogne | ce576715-5360-43a9-a11a-6a0f76b09050 | `france-3_bourgogne-franche-comte` |
| `france-3-bretagne` | France 3 Bretagne | feb87a79-eccb-4091-bfe4-bdb1d07c585b | `france-3_bretagne` |
| `france-3-centre-val-de-loire` | France 3 Centre-Val de Loire | 8abdcdea-e644-4c17-841a-8d838dc9ec02 | `france-3_centre-val-de-loire` |
| `france-3-champagne-ardenne` | France 3 Champagne-Ardenne | fdb92cee-b9df-4ea3-9f6f-0a683b4fb9a5 | `france-3_grand-est` |
| `france-3-corse` | France 3 Corse ViaStella | 84591f36-2cc3-4ebb-9aba-4192295c4055 | `france-3_corse-viastella` |
| `france-3-cote-d-azur` | France 3 Côte d'Azur | a540113e-a0e0-45fd-a7a8-5d0ccee6f2ba | `france-3_provence-alpes-cote-d-azur` |
| `france-3-franche-comte` | France 3 Franche-Comté | b00cb1d6-3792-4fc1-8ccb-0d65cc2167a0 | `france-3_bourgogne-franche-comte` |
| `france-3-haute-normandie` | France 3 Haute-Normandie | 891e0b91-0b9c-4398-ba26-baa1ef80c55c | `france-3_normandie` |
| `france-3-languedoc-roussillon` | France 3 Languedoc-Roussillon | 3c8bf404-d859-4312-b3a8-7e63edbba2e9 | `france-3_occitanie` |
| `france-3-limousin` | France 3 Limousin | 45e0880a-0d47-4e16-ada6-d6e1e9326a79 | `france-3_nouvelle-aquitaine` |
| `france-3-lorraine` | France 3 Lorraine | 7e5cbdf4-1c89-48bd-bbf1-d8144bdb5d02 | `france-3_grand-est` |
| `france-3-midi-pyrenees` | France 3 Midi-Pyrénées | 807d966c-1031-42f4-b0b8-14f4c4d840d8 | `france-3_occitanie` |
| `france-3-nord-pas-de-calais` | France 3 Nord-Pas-de-Calais | 3c7d6c36-68c8-45d8-b919-0911c44b81c6 | `france-3_hauts-de-france` |
| `france-3-paris-ile-de-france` | France 3 Paris Île-de-France | df2fbe9f-a666-4af2-bfd6-3213189c2078 | `france-3_paris-ile-de-france` |
| `france-3-pays-de-la-loire` | France 3 Pays de la Loire | af5476dd-0164-43d6-8dc8-4f1841bd4cde | `france-3_pays-de-la-loire` |
| `france-3-picardie` | France 3 Picardie | 94dd505f-23b5-48c9-ac20-249fc0601b53 | `france-3_hauts-de-france` |
| `france-3-poitou-charentes` | France 3 Poitou-Charentes | 03fa6a93-c4b7-4616-944b-faa6914bea6e | `france-3_nouvelle-aquitaine` |
| `france-3-provence-alpes` | France 3 Provence-Alpes | 4931dbef-64e5-4293-8271-56188e794bcf | `france-3_provence-alpes-cote-d-azur` |
| `france-3-rhone-alpes` | France 3 Rhône-Alpes | 08f8633e-4963-4ddc-a2eb-8d5531f5c83f | `france-3_auvergne-rhone-alpes` |
| `noa` | NoA | ea65a32f-11ed-11ea-8b6e-0050568b2441 | `france-3_nouvelle-aquitaine` |

- [ ] **Step 1: failing tests**
  - `FtvRegionsTest`: 25 antennas, 25 distinct ids and k7 ids, 13 distinct pages.
  - `FtvLiveSourceTest`: without a choice, the list and `directory` are those of PR 2. With `france-3-bretagne`: one more Chaîne, number 28, place 3, `hasGuide` false, `now` null, listed even though `generic/directs` does not have it. Its Flux is `HLS`, asked under `feb87a79-…`. `offers(france-3-alsace)` is false and `offers(france-3-bretagne)` true once `choiceReady` has returned.
  - `LiveCatalogTest` ``a stored region that is no longer chosen never shows``; ``28 is unknown until a region is chosen``.
  - `RegionLiveFollowerTest`: from Bretagne to Alsace, `forget({france-3-bretagne})` then `refresh(force = true)`; same on a Profile switch; nothing when the choice does not change.
  - `LiveProbesTest`: one probe per antenna, up to the signed URL.
- [ ] **Step 2:** CI red, implement, CI green. `LiveDial` keeps its `Set<Int>`: it only decides whether a first digit waits, and 26 and 27 already make 2 wait. The lookup reads the catalog anew.
- [ ] **Step 3: logo.** From `item.images[]` of type `logo` on the region's page, asked once per process when the store has none, off the listing's path: a failure leaves the name on the card and never delays the row. Test: a 500 on the page still lists the region.
- [ ] **Step 4: Paramètres › Direct** as in the validated mockups. Titles « Ma région » and « Mon territoire »; first choice « Aucune » / « Aucun ». « Mon territoire » appears in PR 4 only.
- [ ] **Step 5:** `SPEC.md`: 24 of 24 antennas and NoA measured; HLS AES-128 (NoA: DASH), 432 to 1080p, window 61 s, no programme information, five ids found through the local news pages.

A pause longer than the 61 s window comes back to the Direct through the existing `ERROR_CODE_BEHIND_LIVE_WINDOW` path (`LivePlayback.kt:234`); checked by hand on the emulator with a 2 min pause.

### Task 6: the region's replay

**Files:** Modify `provider/francetv/FtvProvider.kt`, `app/ui/Providers.kt`, `ProviderGroups.kt`, `HomeScreen.kt` (`HomeTop`, `loadHomeTop`, the `genreRails` call). Test new `FtvRegionProviderTest`, `CatalogSearchTest`, `GenreFiltersTest`, `HomeRailsTest`. Fixture `ftv_channel_france-3_bretagne.json`, from the capture of 2026-12-31, images pruned.

**Interfaces:** `FtvProvider` gains `heldElsewhere: suspend () -> Set<ShowId> = { emptySet() }` and `regions: () -> List<String> = { emptyList() }` (the chosen pages). `Providers.all` puts the chosen page's Provider right after the national France TV ones; its `Channel` is `(page, antenna name)`. `Providers.regionIds(): Set<String>` gives Home what to leave out.

- [ ] **Step 1: failing tests**
  - The fixture gives 24 Programmes, `ftv::france-3_bretagne_ici-12-13-bretagne` among them.
  - ``a Programme that a national Chaine lists stays there``: `heldElsewhere` holding `sport_le-lundi-c-est-rauzy` leaves 23.
  - `homeOf(ftv::france-3_bretagne_littoral)` is `france-3_bretagne` when that page is chosen, else `france-3`.
  - Search over the listed Chaînes finds « Littoral » with the region and not without it.
  - The « France TV » chip includes the region's page.
  - `loadHomeTop`: a region adds nothing to the Genre rails; a pinned regional Programme is in Favoris.
- [ ] **Step 2:** CI red, implement, CI green.
- [ ] **Step 3:** `SPEC.md`: 13 pages, 19 to 61 Programmes each, 208 to 733 KB, news kept 7 days, eight Épisodes sampled (Bretagne, Occitanie), all without DRM.

**Device check:** region chosen on Profil A only, switch to B and back; 28; a regional news Épisode; Sync between the emulator and a second device.

**Mockups** of « Ma région » and « Mon territoire »: validated by Arnaud on 2026-12-31.

**Rulings while coding PR 3:**

| Plan | Code | Why |
|---|---|---|
| `LiveChannel.hasGuide`, stored | `LiveChannel.antenna` (network, short name), `hasGuide` derived from it | The card needs the short name and the network too; one field says the three. |
| `core/data/ProfileRegions.kt` | `core/profile/ProfileRegions.kt`, on `ProfileValue`, taken out of `ProfileSettingsStore` | The same rules for both, written once. |
| Alphabetical order of name | Of short name, NoA among the others | As in the validated mockups. |
| `heldElsewhere()` gives a set | It is asked about the Programmes of the page | The catalogue answers for a list of ids without reading everything. |
| `Providers.regionIds()` | `FtvRegions.withoutLocal()` | A pure function, tested. |
| The logo asked once on its own | Read on the replay's listing | No extra request, nothing that can fail alone. |
| One release build per PR | One final build, then the box | Arnaud, 2026-12-31. |

## PR 4: La 1ère (`feat/116-la-1ere`)

### Task 7: « Mon territoire »

**Files:** `FtvRegions.kt`, `FtvLiveSource.kt`, `FtvFluxResolver.kt`, `LiveErrors.kt`, `Providers.kt`, `LiveSettingsScreen.kt`, `LiveProbes.kt`, `SPEC.md`. Tests beside them. Fixtures `ftv_k7_live_mayotte-1ere.json` and `ftv_k7_live_geoblocked_guadeloupe-1ere.json` (recorded), `ftv_channel_la1ere_mayotte.json` (from the capture).

| id | name | k7 id | page | 2026-12-31 |
|---|---|---|---|---|
| `la1ere-guadeloupe` | Guadeloupe La 1ère | 1d08fa3f-cf00-481d-a53c-a9d4a46c91ff | `la1ere_guadeloupe` | refused |
| `la1ere-guyane` | Guyane La 1ère | f6f03910-bcf3-4fa9-8ee9-0e07587a0be1 | `la1ere_guyane` | refused |
| `la1ere-martinique` | Martinique La 1ère | 19b91b27-d508-4597-a1dd-b8b920309785 | `la1ere_martinique` | refused |
| `la1ere-mayotte` | Mayotte La 1ère | f108af4a-a82a-4637-a008-c74713036565 | `la1ere_mayotte` | plays |
| `la1ere-nouvelle-caledonie` | Nouvelle-Calédonie La 1ère | d718bf92-092d-486f-9497-cd8aadeabcee | `la1ere_nouvelle-caledonie` | plays |
| `la1ere-polynesie` | Polynésie La 1ère | 2416a630-4d98-4954-ad69-18902a030bb1 | `la1ere_polynesie` | refused |
| `la1ere-reunion` | Réunion La 1ère | 5e959b18-89d2-458b-8db7-1f1fba23b98f | `la1ere_reunion` | refused |
| `la1ere-saint-pierre-et-miquelon` | Saint-Pierre et Miquelon La 1ère | cdd50948-0465-4ac6-ab73-c4da11088121 | `la1ere_saint-pierre-et-miquelon` | refused |
| `la1ere-wallis-et-futuna` | Wallis et Futuna La 1ère | 229852d7-0bdc-46c4-aba4-3764d31beec7 | `la1ere_wallis-et-futuna` | refused |

**Interfaces:** `FtvFluxResolver.resolve` turns a k7 answer 422 into `ContentUnavailableException(Reason.GEOBLOCKED)`, in Direct and in replay.

- [ ] **Step 1: failing tests**
  - A k7 422 throws `ContentUnavailableException` with `GEOBLOCKED`; a 500 stays an `FtvHttpException`.
  - With Mayotte chosen, `liveChannels()` asks its k7 once and lists it: number 29, place 29, no guide. With Guadeloupe and the 422, it is left out and the others stay. A 500 or a timeout on that k7 keeps it listed.
  - `LiveErrors` gives `player_error_geoblocked` for that exception.
  - The probe of a refused territory is `NotChecked`, not a failure.
  - The nine pages route like the regions (`homeOf`, search, chip).
- [ ] **Step 2:** CI red, implement, CI green.
- [ ] **Step 3:** « Mon territoire » in Paramètres › Direct. A hint line: « Depuis l'Hexagone, France TV ne diffuse en direct qu'une partie de ces antennes. Le replay reste accessible. »
- [ ] **Step 4:** `SPEC.md`: 7 of 9 refused (422, code 2009), access changes over time (Mayotte refused on 2026-12-21), 34 to 77 Programmes a page; 32 of the 33 replay Épisodes sampled resolve, one in Polynésie is refused.

**Rulings while coding PR 4:**

| Plan | Code | Why |
|---|---|---|
| Any k7 422 is `GEOBLOCKED` | Only a 422 whose body says `code: 2009` | k7 also answers 422 for « no download » (2022): saying « bloqué dans ta zone » there would be false. |
| Nothing on the wait | The listing waits 3 s at most for k7 | A slow answer on one antenna must not hold all of France TV. |
| Nothing on the retry or the health | A refusal by country is not asked twice and is not recorded as an outage | It is an answer, as in replay. |
| Region and territory merged as one unit, one date | One date each (`regionAt`, `territoryAt`) in `profile_regions` and `SyncRegion` | Chosen on two devices between two Syncs, the later one erased the other. Version 9 was not released yet. |
| Nothing on a pin common to La 1ère | It is read once on its own page, without waiting for the territory's first listing | One request more; its place is right once the listing is read. |
| Hint: « Depuis l'Hexagone… » | The text of the validated mockup | Arnaud, 2026-12-31. |

## PR 5 to 7: gated on measures

No code, and no detailed task, until the measure is in. Each then gets an addendum here with its interfaces and tests, approved by Arnaud.

| PR | What is missing | Who | Stops if |
|---|---|---|---|
| 5. RMC/BFM Direct: BFM TV 13, RMC Story 23, RMC Découverte 24, RMC Life 25 | Nothing: addendum below | | Its addendum is not approved |
| 6. RMC+ replay | The catalogue in full (Programmes, Saisons, paging) | Claude, from the pages Arnaud saves | Its addendum is not approved |
| 7. TV5MONDE+ replay | Flux, DRM, account | Arnaud opens a video in his browser and gives the stream type and any licence call | Same |

Already known, and kept for the addenda:

- BFM TV has a public HLS, 270 to 540p, no key, no DRM, no account, no subtitle track, window 63 s (measured by Arnaud on 2026-12-31). Its `PROGRAM-DATE-TIME` was 17 days ahead: the delay to the Direct cannot be read from it. It is accepted at 540p unless RMC+ gives better.
- RMC+ pages (`bff.rmcplus.fr/v1/page?page_type=…&page_id=…&model=web`, measured by Arnaud on 2026-12-31) answer without an account: titles, timetable, Programmes, Épisodes, end of availability, but no `video`. The player says `authent: true` for the four Chaînes and the three replay videos read: through RMC+, their Flux needs a free account.
- RMC+ replay, with a free account (Arnaud's browser, 2026-12-31): the page's `player` section, or `/composant/contenu/<id>?source=cms&type=player&model=web`, then carries `video.stream.dash`, `video.stream.hls`, `video.drm.play_token` with its expiry, and `video.drm.widevine.license_server_url` (`lic.drmtoday.com/license-proxy-widevine/cenc/`, the licence service the app already uses for M6+). DASH, 360 to 1080p, audio `fr`, no text track, one Period as long as the Épisode: no stitched ads (they come from a VMAP the player asks for).
- RMC Story in Direct, same account: the same `player` section with `video.stream.hls` only, and the same `video.drm` (`play_token`, its expiry, the same Widevine licence URL). HLS 1080p, `SAMPLE-AES` with Widevine, PlayReady and FairPlay keys, 63 s window, `live-cdn-rmcstor-rmcbfm-fr-euw1.rmc.bct.nextradiotv.com`. The playlists carry a `bpkio` session: whether the ad breaks are replaced is not known.
- Sign-in: `connect.rmcbfm.com` (its robots.txt closes nothing; public page and scripts read on 2026-12-31) takes the e-mail and password on one page, no captcha seen. It posts them to `/api/gateway` (`endpoint: sign_in`) and gets Amazon Cognito tokens, a refresh token among them. A `/device` page with a `user_code` exists too: a sign-in by code, made for televisions; how a television asks for its code is not known.
- Sent from outside that page, the sign-in is refused: 403 `CSRF_ORIGIN_REJECTED` (Arnaud, 2026-12-31). The page has two other ways in, seen in its public scripts: shown inside a mobile app's web view, and the code for televisions (`circuit=ctv`), whose television side is not published.
- Arnaud's decisions (2026-12-31): RMC+ stays in 1.6.0; not the real sign-in page inside Replaybox; the app may send the `Origin` of RMC+'s page with the user's own e-mail and password, an exception to his rule on protections. DRM and licences stay untouched. Measured the same day with `rmc_connexion.py`: it works, PR 5 and 6 are built on it.
- With that sign-in (Arnaud, 2026-12-31): Cognito tokens valid 60 min, no challenge asked. `bff.rmcplus.fr` takes the access token as `Authorization: Bearer`; the play token lasts 24 h. The refresh token is refused in `InitiateAuth` (400 `UnsupportedOperationException`); the app does not need it, `AccountSession` signs in again.
- The four Chaînes through RMC+, all HLS, 540 to 1080p (RMC Life from 360p), no subtitle track. BFM TV: no key, no DRM. The three others: `SAMPLE-AES` with Widevine. Window 63 s, 345 s for RMC Life, which had 3 discontinuities.
- Replay, three videos: DASH and HLS, 360 to 1080p, Widevine, one Period. Two of them have a French text track.
- `page?page_type=direct&page_id=bfmtv` gives the programme on air of the 16 Chaînes in one request, without an account: section `epg`, `items[].id_chaine`, `items[].items[]` with `titre`, `debut_programme`, `fin_programme`. `bff.rmcplus.fr` has no robots.txt (404).
- Masked answers: `~/.replaybox/measures-2026-12-31/rmc/compte/`.
- `www.rmcplus.fr/robots.txt` leaves `/direct/` and `/video/` open to ordinary robots: the nightly probe may run. RMC+'s themed and event channels stay out, like the other FAST channels.
- New groups `rmc` (« RMC+ ») and `tv5monde` (« TV5MONDE+ »): a chip, a Paramètres entry, Santé, an entry in `KNOWN_PROVIDERS` and in `Probes.all`. TV5MONDE's Direct stays with France TV.
- **A nightly probe is a robot.** On `tv5mondeplus.com`, `*/play` is closed to all of them: the probe stops at the catalogue if the Flux needs such a page. If the app itself cannot get a Flux without it, that goes back to Arnaud before any code. The same check of robots.txt comes before the RMC probe.

## Addendum: PR 5, RMC/BFM in Direct (`feat/116-rmc-live`)

**Status:** approved by Arnaud on 2026-12-31, to be done right after France 24. The mockups of the regions follow.

| Subject | Rule |
|---|---|
| Without an account | BFM TV alone, from its public address, 540p. |
| With a free RMC+ account | The four Chaînes, up to 1080p. |
| Account | « RMC+ » in Paramètres, the same page as TF1+ and M6+: e-mail and password, encrypted on the device. No new screen, so no mockup. |
| Sign-in | `Origin: https://connect.rmcbfm.com`, for the sign-in request only. Nothing else is imitated. A new refusal shows an error; no further workaround without Arnaud. |
| Replay link | None in this PR; it comes with PR 6. |
| « Recommencer » | Goes away once the start leaves the window (63 s), as on LCI. Never on BFM TV, whose stream clock is 17 days ahead. |
| Nightly probe | No account in CI: the four are still in the timetable, and BFM TV goes up to its public manifest. |

### Task 8: the RMC+ account

**Files:** create `provider/rmc/RmcAuth.kt`; modify `ReplayboxApplication.kt` (store `rmc`), `ProviderGroups.kt` (`RMC = "rmc"`, « RMC+ », no replay Chaîne yet), `LiveErrors.kt`; test `RmcAuthTest.kt`, `LiveErrorsTest.kt`.

**Produces:** `class RmcAuth(store: StoredCredentials, scope: CoroutineScope, client: OkHttpClient, elapsed: () -> Long, wallClock: () -> Long) : ProviderAccount`, with `suspend fun token(refused: String? = null): String?` over `AccountSession`, like `Tf1Auth`.

- [ ] **Step 1: failing tests.** The request is a POST to `https://connect.rmcbfm.com/api/gateway` with the `Origin` above and `{"endpoint":"sign_in","payload":{"email","password","clientId":"1lof3c1vu7mscui8sfaal9qq2j"},"withRawResponse":true}`; the e-mail is trimmed and lowercased. `AuthenticationResult.AccessToken` is the session, its lifetime read from the token. `__type` (after any `#`): `NotAuthorizedException` and `UserNotFoundException` give `INVALID_CREDENTIALS`; `TooManyRequestsException` and `LimitExceededException` give `ACCOUNT_LOCKED`; any other code, `CSRF_ORIGIN_REJECTED` or a `ChallengeName` included, gives `REJECTED` with that code; an HTTP 5xx is `SERVICE`. No message holds the e-mail, the password or a token.
- [ ] **Step 2:** CI red, implement, CI green.

### Task 9: the four Chaînes

**Files:** create `provider/rmc/RmcHttp.kt`, `provider/rmc/RmcLiveSource.kt`; modify `LiveSources.kt`, `Providers.kt`, `healthCheck/.../LiveProbes.kt`, `LiveProbesTest.kt`, `SPEC.md`, `DESIGN.md`; test `RmcLiveSourceTest.kt`, `LiveSourcesTest.kt`. Fixtures from the masked answers: `rmc_direct_page.json`, `rmc_player_bfmtv.json`, `rmc_player_rmc_story.json`, `rmc_player_no_account.json`.

**Consumes:** `RmcAuth.token(refused)`. **Produces:** `class RmcLiveSource(override val groupId: String, http: RmcHttp, signedIn: suspend () -> Boolean, token: suspend (refused: String?) -> String?) : LiveSource`, and `RmcLive.CHANNELS`, `RmcLive.ACCOUNT_IDS` (BFM TV is not one).

- [ ] **Step 1: failing tests.**
  - `directory`: `bfm-tv` 13, `rmc-story` 23, `rmc-decouverte` 24, `rmc-life` 25. Without an account `liveChannels()` lists BFM TV alone; with one, the four, each with its programme and times, in one request.
  - `liveStream(bfm-tv)`: without an account the public address, nothing asked to RMC+; with one, `video.stream.hls`, no licence. If RMC+ or the account fails, BFM TV falls back to the public address, after 5 s at most.
  - `liveStream(rmc-story)`: HLS, `licenseUrl` from the answer, header `x-dt-auth-token` with `play_token`, `licenseResponseField` `license`. A new player answer for each Flux.
  - A 401, a 403, or an answer without `video`, renews the token once; a second one is an `AccountException` `NOT_ALLOWED`. Without an account: `NOT_SIGNED_IN`, no request.
  - Signing out removes the three Chaînes and keeps BFM TV.
- [ ] **Step 2:** CI red, implement, CI green, then `health-check` by hand on the branch.
- [ ] **Step 3: on the emulator, with Arnaud's account typed by him.** The licence is the one part not measured yet: the header and the JSON answer are those of M6+, on the same address. Then 30 min of RMC Story and of BFM TV; RMC Life across a discontinuity; pause and return; BFM TV's `PROGRAM-DATE-TIME`, 17 days ahead, must not break the Direct button nor the playback speed (a failing test first if it does).

## Addendum: PR 6, RMC+ replay (`feat/116-rmc-replay`)

**Status:** written on 2027-01-01. Arnaud asked that day to plan and code both replays in parallel, without a separate approval. Stacked on `feat/116-la-1ere`.

**Measured** on answers that Arnaud saved on 2026-12-31 and 2027-01-01. Claude sent no request to RMC or BFM.

- 14 pages (`accueil`, 5 categories, 8 Chaînes) show 635 Programmes: 15 tiles per list, `total_items` says how many the list has, `voir_plus.endpoint` leads to the whole list (`page_type=mosaique`).
- A whole list takes `page_size=200` (200 of 645, 180 KB); 700 answers 400. `page=2`, `page_number=2` and `offset=50` are ignored: nothing is known past 200. Every request needs `model=web`. `page_size` barely lengthens a category page.
- 61 lists are cut, 53 once the ones starting with the same tiles are merged. The two whole lists that were saved add 42 Programmes: 677 in all. What the others add is not measured.
- A tile names its Programme in `background_image.alt`, its page in the action `lien` (`page_type=fip`). A `fip-edito` page was never read; its tile carries the id of the ordinary page when that id is a number (checked on one: 18395).
- `infos_survol.etiquette` gives `nature` and `genre` on the 14 pages; the tiles of a whole list have neither.
- Programme page: `herobannerFIP`, then tabs. « Épisodes »: one rail per Saison. « Replay »: one rail, without Saison. A film has no tab, and « regarder » plays it. 65 Épisodes came in one rail; no rail was seen cut.
- Dates: `info_publication` and `info_diffusion` are used for one another; only `texte` tells (« Disponible jusqu'au », « Diffusé le »).
- Player answer with an account: `video.stream.dash`, `video.drm.widevine.license_server_url`, `video.drm.play_token`. Without one: the same without `video`.

| Subject | Ruling | Cost if wrong |
|---|---|---|
| Visible | Only while an RMC+ account is stored, exactly as M6+ (Arnaud, 2027-01-01: no false hope). Without one: no chip, nothing in Genres nor Recherche, no listing request. Signing in or out needs no restart. | None: his decision. |
| After a sign-out | As M6+: pins leave Home and come back with the account, an Épisode in progress stays in « À suivre » and its Flux says that no account is stored. Santé keeps its last outcome. | One line per Provider in the shared code. |
| Chaîne | One, `rmcplus`, in the group `rmc`; ids `rmc:<id>`. The Chaîne of origin is not shown: no place for it exists. | A later split changes no id. |
| Listing | At most once in 24 h, 40 requests at most: the 14 pages, then whole lists of 200, « Tous les programmes » first, then the longest. Lists are found in the answers. | `RmcCatalogue` alone changes. |
| Past 200 titles | A known limit, not an incomplete listing. A failed request is one: what was listed stays. | A few Programmes missing. |
| Failures | More than 5, or a 401, 403 or 429, and nothing more is asked. Among the 14 pages the refresh fails; among the whole lists the pages make an incomplete listing. A 404 or a 400 is a page gone; more than two make the listing incomplete. | A constant each. |
| After a failure | `RefreshPause`, on the device: 1 h after a failed refresh, 24 h after a 401, 403 or 429, for the listing and the pins read in the background. A pin that fails waits 1 h alone, so a broken page never blocks the listing. Nothing after a lost network; a sign-in clears it. | A new title shows a day late. |
| Same title | The same video: one Programme, under its numeric id. No common video within one list: numbered in its order, « 7 à la maison (2) ». Ids do not change. | The numbers are not Saisons for sure. |
| Text of a Programme | From the tiles with its own id, or its title. A tile with another id and another title is an Épisode's: nothing of it is used but its date and its Genre. | A missing synopsis. |
| Pins | `keepsUnlistedPins`, not `listsRecentOnly`: a pin outside the lists is read from its page, and a Programme without a Genre can still be found by Recherche. | One line. |
| Genres | From `nature`, then `genre`; news, sport and talk shows go to « Sport et info ». A tile without a label takes the Genre of 80 % of the labelled tiles of its list, when there are 5 or more, else the one of a Programme with its title, else none. Téléfilms are films, as on France TV. | A table, `RmcGenres`. |
| Search | Local, as M6+. | |
| Saison | « Saison N » gives its number. « Replay » is one Saison « Épisodes » without numbers, though its tiles say « S1 E30 »: it mixes several Saisons. | The Épisode suivant is missing there. |
| Flux | DASH. 404: « expiré ». No `video`: « expiré » or « pas encore disponible » when the dates of the answer say so; else one renewed token, then `NOT_ALLOWED`. An account without the right and a video withdrawn without a date look the same: one sentence of the replay says both. | A vague sentence in the player. |
| Advertising | None requested. | |
| Downloads | Not offered (`DownloadOffer`). | |
| Nightly probe | `rmc`, anonymous: the home page, one Programme, its Épisodes. No player. | |

### Task 10: reading the answers

**Files:** create `provider/rmc/RmcParsers.kt`, `RmcGenres.kt`, `RmcCatalogue.kt`; tests `RmcParsersTest`, `RmcGenresTest`, `RmcCatalogueTest`; fixtures `rmc_page_*.json`, `rmc_list_*.json`, `rmc_fip_*.json`, cut down from the saved answers.

**Produces:** `RmcParsers.rails(body): List<RmcRail>`, `RmcParsers.programme(id, body, now): RmcProgramme`, `RmcGenres.map(nature, genre): Set<Genre>`, `RmcCatalogue.lists(rails, max): List<RmcRail>`, `RmcCatalogue.shows(rails, now): List<Show>`.

- [ ] Failing tests: tiles of a page and of a whole list; a banner, an object in place of a list, a `fip-edito` with and without a number, an extra; lists cut, merged and ordered; a Genre inherited, or none; three Saisons, newest first; « Replay » without numbers and without « Bonus »; a film; an Épisode past its end; which date is which.

### Task 11: the Provider

**Files:** create `provider/rmc/RmcProvider.kt`, `RmcPlayer.kt` (shared with `RmcLiveSource`); modify `RmcHttp.kt`; tests `RmcProviderTest`, fixtures `rmc_player_episode*.json`.

**Produces:** `RmcProvider(http, token, localSearch, clock) : Provider`; `RmcHttp.page(id)`, `wholeList(endpoint)`, `programme(id)`.

- [ ] Failing tests: the addresses asked, all anonymous; 200 titles asked once per list; the ceiling; one failure gives `complete = false`, a refusal ends the refresh; one request for a whole Programme page; the Flux and its licence; one renewal, never the same token twice; no account, no request; 404 and dates.

### Task 12: in the app

**Files:** modify `Providers.kt`, `ProviderGroups.kt`, `GenreGridScreen.kt`, `HomeScreen.kt`, `PlayerScreen.kt`, `ShowScreen.kt`, `DownloadActions.kt`, `core/download/DownloadRules.kt`, `strings.xml`, `SPEC.md`; create `healthCheck/.../RmcProbe.kt`; modify `Probes.kt`, `healthcheck-status.js`, `healthcheck.yml`; test `RmcRoutingTest`, `StaleNoticeTest`, `LiveSourcesTest`, `DownloadRulesTest`, `healthcheck-status.test.js`.

- [ ] Failing tests: the Chaîne is there with an account, gone without, back after a new sign-in; the chip follows; `rmc:` ids go to `rmc`; the notice and the player say « RMC+ »; no download offered.
- [ ] CI red on those tests alone, implement, CI green. `health-check` is started by the main session.
- [ ] On a device, by the main session: a Flux with its licence (never played from the app's code yet), the French text track, a film, an Épisode suivant, signing out and in.

## Addendum: PR 7, TV5MONDE+ replay (`feat/116-tv5monde-replay`)

**Status:** coded, stacked on PR 6, reviewed once (the rulings below follow that review). On 2027-01-01 Arnaud asked to write the plans and code both replays in parallel, without a separate approval.

Catalogue, measured by Claude on 2026-12-31 and 2027-01-01 (base `v1/customer/TV5MONDE/businessunit/TV5MONDEplus` of `api.tv5mondeplus.com`, public, no account; its `robots.txt` answers 403, so it states no rule):

- `content/asset?assetType=TV_SHOW|MOVIE&pageSize=100&pageNumber=N&onlyPublished=true&allowedCountry=FR`: 706 Programmes and 546 films, so 8 + 6 = 14 requests. `fieldSet=PARTIAL` gives images without their type: no poster can be told from them. Naming `localized.images.type` and the other nested fields in `includeFields` gives it back: 185 KB on the wire and 610 KB of JSON for 100 films.
- `content/asset/<id>?includeSeasons=true&includeEpisodes=true`: one request for a Programme, 6 to 9 KB, provided each `seasons.…` field is named.
- `content/search/query/<text>?types=TV_SHOW,MOVIE&allowedCountry=FR`: results under `items[].asset`, fields asked for with the prefix `asset.`. It honours the country.
- **What France gets.** A publication belongs to products (`channel-XX_74079A`, one per regional signal) and has its own countries and dates. France is served by `channel-61` and `channel-29` alone: with « `countries` is empty or holds FR » on one of those two, 100 Programmes of 100 and 38 films of 38 agree with the server's own filter. That filter ignores the dates: of the 76 French titles of a page, 2 were not online yet and 1 no longer was. The same test without the product would list Épisodes that do not play in France.
- Two Saisons of one Programme may have the same number (« Le journal Afrique », two « 2025 »). News and magazines number their Saisons by year. An end in the year 3999 or 4000 means none.
- An unknown id answers 404 `UNKNOWN_ASSET`.

Playback, measured by Arnaud on 2027-01-01: an anonymous session of 30 days (`POST v2/…/auth/anonymous`), then `entitle` and `play`. 5 videos of 5: one DASH format, Widevine, to 1080p, H.264 and AAC, one Period, no stitched ads, WebVTT tracks in the manifest when there are any.

Not measured: the licence answer, the refusals of `play` (country, expired), a smaller size of the images.

| Subject | Ruling | Cost if wrong |
|---|---|---|
| Ids | `tv5:<asset>` for a Programme and an Épisode, `tv5:<asset>:<n>` for a Saison, as on Arte. | |
| Listing | Once a day (`listingMaxAgeMs` 24 h), one page at a time, 20 requests a day at most, retries included. A failed page, or an empty one where titles are announced, is missing. A refusal, a lost network or more than 2 missing pages end the pass; whatever was read is stored with `complete = false`, which drops nothing. `Tv5Day`, on the device, keeps the missing pages and the count: an hour later they alone are asked. Only a pass without one page fails. | A new Programme shows a day late, and is found by Recherche meanwhile. |
| After a failure | `RefreshPause`, shared with RMC+: 1 h after a failed refresh, 24 h after a refusal, for the listing and the Programmes read in the background. Never for what the viewer opens, nor after a lost network. | |
| Dates in the listing | Countries and dates are asked with the listing, and a title outside its dates is not listed. | A title that opens during the day shows the next day. |
| Recherche | Each server's answer shows when it arrives. The results on screen move once at most: the second server's go after. | The best title of the slower server sits under the others. |
| France | The two products above. Other products are ignored. | If TV5MONDE adds a product for France, its Épisodes are missing until the list is corrected. |
| Saisons | Same number: one Saison. Numbered by year (1900 and more): the title of TV5MONDE, without a number, newest Épisode first and no Épisode suivant, as the magazines of Arte. | A fiction numbered by year would read from its end. |
| Genres | Table on `category_new`. Info et société, Sport → Sport & Info; Culture et art de vivre → Documentaire, as Arte's Découverte and Culture pop. `subcategory_new` only refines films and series (policier, comédie, drame) and takes music and shows to Concerts & Spectacles. No known category: no Genre. | A cookery show sits in Documentaire. |
| Pins | Not kept after the Programme leaves the listing, as on TF1+ and France TV: this listing is the whole catalogue. | |
| Session | Random id made by the app, encrypted file `replaybox_tv5monde_session`, outside the accounts, the Synchro and the local handoff. Renewed once per press, after a 401 or a 403 whose word names the session or the token. | If TV5MONDE+ refuses a session by a 403 without a word, no Flux plays until the session ends. |
| Licence | Raw Widevine answer, no header of ours (`licenseResponseField = null`), set in `Tv5Parsers.stream` alone. | No TV5MONDE+ Flux plays until it is corrected there. |
| Refusals | `GEO…` → GEOBLOCKED, `…EXPIRED` (not a session) and 404 → EXPIRED, read in the `message` of the answer, whose 404 shape alone is measured. Anything else: the generic sentence. | A refusal by country reads as a generic failure. |
| Downloads | None: one rule, `DownloadOffer.allows`, shared with RMC+, for the Épisode and for the Saison. | |
| Direct to replay | None: TV5MONDE's Direct comes from France TV, whose ids are not those of TV5MONDE+. | |
| Nightly probe | One listing page, then the first of 8 Programmes with a Saison. A 403 is « not checked ». No session, no Flux. | |

It adds a chip on Home, an entry in Paramètres and a Santé line with the components that exist: no new screen, no mockup.

### Task 13: the catalogue

**Files:** create `provider/tv5monde/Tv5Http.kt`, `Tv5Parsers.kt`, `Tv5Genres.kt`, `Tv5Provider.kt`, `Tv5Day.kt`, `provider/api/RefreshPause.kt` (from `RmcPause`), `KeptState.kt`, `Stamp.kt`. Tests `Tv5ParsersTest`, `Tv5GenresTest`, `Tv5ProviderTest`, `OkHttpTv5TransportTest`. Fixtures `tv5_*.json`, cut from real answers.

**Interfaces:**
- `Tv5Transport.send(Tv5Request): String`; `Tv5HttpException(code, reason)`, `Tv5UnreachableException`, `Tv5UnreadableException`.
- `Tv5Http.listing(type, number, mayRetry)`, `programme(id)`, `search(text)`: the answer as text, parsed by `Tv5Provider`.
- `Tv5Parsers.page(text, now): Tv5Page`, `programme(text, show, now): List<Tv5Season>`, `search(text, now)`, `stream(text)`.
- `ServerReached` (`provider/api/`, from PR 6): shared with Arte and RMC+.
- `Tv5Genres.map(categories, subcategories): Set<Genre>`.
- `Tv5Provider(http, sessionStore, pause, day, clock) : Provider`, `CHANNEL_ID = "tv5mondeplus"`.

- [ ] Tests: ``a listing reads every page of both types, one at a time``, ``a failed page leaves the listing incomplete``, ``an hour later the missing pages alone are asked, by another process too``, ``too many failed pages end the pass, which keeps what it read``, ``no more than twenty requests a day, retries included``, ``a refusal is not asked again and ends the pass, which keeps what it read``, ``the listing holds what France can watch now, dated by France alone``, ``an Épisode not published for France is left out``, ``two Saisons of the same number are one``, ``a Saison numbered by year reads newest first``, ``a film is one Épisode``.

### Task 14: the session and the Flux

**Files:** create `provider/tv5monde/Tv5Session.kt`; modify `app/ReplayboxApplication.kt`, `app/ui/PlayerScreen.kt`. Tests `Tv5SessionTest`, `Tv5StreamTest`, `SharedPrefsTv5SessionStoreTest`, `ReplayErrorsTest` (the player).

**Interfaces:** `Tv5SessionStore { load(); save(Tv5SavedSession) }`; `Tv5Session.token(refused: String? = null): String`; `Tv5Http.signIn(deviceId)`, `play(asset, token)`; `ReplayErrors` (PR 6) knows `Tv5HttpException`, for the player.

- [ ] Tests: ``one sign-in for callers arriving together``, ``the session is kept until it ends, across processes``, ``a refused session is renewed once``, ``a second refusal is told, without a third request``, ``a refusal by country is no reason to sign in again``, ``a 403 is the session's fault only when it says so``, ``nothing secret in an error or in a text``.

### Task 15: the app around it

**Files:** modify `ProviderGroups.kt`, `Providers.kt` (`all`, `resolveShow`, `groupOfId`), `GenreGridScreen.kt`, `HomeScreen.kt` (`staleNotice`), `SearchScreen.kt` (`openShow`, `SearchFusion.search`), `SearchModel.kt`, `ShowScreen.kt`, `DownloadRows.kt`, `core/download/DownloadRules.kt`, `strings.xml`. Tests `Tv5RoutingTest`, `LiveSourcesTest`, `StaleNoticeTest`, `DownloadRowsTest`, `DownloadRulesTest`.

- [ ] Tests: ``tv5 ids go to TV5MONDE+``, ``its chip has its own name``, ``tv5mondePlusIsNamed``, ``a result of a Chaîne that asks its server is listed before its page opens``, ``no download for an Épisode of TV5MONDE+``, ``each server's answer shows when it arrives, and the search ends with the last``, ``the results move once at most, later answers go after what is on screen``.

### Task 16: the nightly probe and SPEC

**Files:** create `healthCheck/…/Tv5Probe.kt`; modify `Probes.kt`, `.github/scripts/healthcheck-status.js` and its test, the choices of `.github/workflows/healthcheck.yml`, `SPEC.md`.

## Before the release

- [ ] On the box, after Arnaud's go: TV5MONDE and France 24, 30 min each; 26, 27, 28, 29 and 13 with the real remote; a Profile switch with two regions; Home's start time against 1.5.0.
- [ ] Status point to Arnaud, with what was not checked on a device. Release notes and version prepared. Nothing published without his go.

## Changes in `ROADMAP.md` (approved, made in PR 1)

In « Plus de Chaînes (1.6.0) »: CNews, CStar and T18 leave (stream reserved on Dailymotion); replay of the region, of the territory, of RMC+ and of TV5MONDE+ comes in; the boxes follow the seven PRs. `PRD.md` does not change.
