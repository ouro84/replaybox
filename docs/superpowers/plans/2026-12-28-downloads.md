# Téléchargements (1.4.0) Implementation Plan

> For agentic workers: one PR per section, on top of `release/1.4.0`, never `main`. TDD,
> `superpowers:executing-plans` inside a PR. UI goes through `impeccable` and stays within `DESIGN.md`.

**Goal:** download an Épisode or a Saison on a phone or a tablet, watch it without network, and have it go once watched.

**Architecture:** the whole queue sits in Media3's `DownloadManager`, one at a time, so its foreground
service never has to start again from the background (Android 12+ forbids it). A queued Épisode carries no
address: `EpisodeDownloader` resolves the Flux when its turn comes, and again at each retry, since signed
addresses expire. What the app shows (titles, owners, licence, dates) is ours, in one JSON file; Media3's
index only says how far each one is. Room stays at version 8.

**Spec:** issue #62; `ROADMAP.md` « Hors-ligne (1.4.0) »; `SPEC.md` « Téléchargement : ce que chaque Provider
accorde » and « Essai : lire sans réseau »; `CONTEXT.md` « Téléchargement ».

## Global constraints

- minSdk 26, targetSdk 34, Media3 1.9.5, tv-foundation alpha07, Compose 1.6.x at most: no upgrade.
- No DRM is circumvented: a licence is asked from the Provider's own server and kept by Android's CDM.
- The box does not change: no entry, no service started, no permission asked there.
- Nothing signed (address, token) in the JSON file's log lines, in fixtures or in captures.
- 720p at most; French and original audio, audio description when the Profil chose it; French subtitles.
- 500 MB (500 000 000 bytes) stay free. Nothing is deleted to make room.
- Zero network in unit tests. French UI strings in `values/strings.xml`, the rest in English.

## Review focus

1. A Saison queued for hours: each Flux is resolved at its turn, no address resolved at the tap is used.
2. The address signed again after a cut: what is on the disk is kept, not downloaded twice.
3. « Annuler » or « Supprimer » while the Flux is being resolved: it stops, and no byte stays behind.
4. The disk fills up half-way: « place insuffisante », not a network failure retried for ever.
5. The app is killed while downloading: at the next opening it goes on, with its titles and owners.

## PR 1: engine (`feat/62-download-engine`), France TV and Arte

Nothing shows in the app yet.

### Task 1: rules without Android (`core.download`)

Files: `DownloadKeys.kt`, `DownloadSizes.kt`, `DownloadSpace.kt` and a test for each.

```kotlin
object DownloadKeys {
    /** "<episodeId>|<path>": no host, no query, no France TV path token. */
    fun of(episodeId: String, address: String): String
    fun belongsTo(key: String, episodeId: String): Boolean
}
object DownloadSizes { fun estimate(episodeId: String, durationSeconds: Int?): Long? }  // null: unknown length
object DownloadSpace { const val KEPT_FREE = 500_000_000L; fun fits(needed: Long, free: Long): Boolean }
```

Tests: two signatures of the same France TV segment give one key; two hosts give one key for M6+; two
segments keep two keys; `ftv::ab` does not own the keys of `ftv::abc`; the estimate of one hour is 450 MB
for France TV, 500 MB for TF1+, 600 MB for Arte, 1.3 GB for M6+ (SPEC, measured on 2 min); `fits` at the
exact limit, and one byte under.

### Task 2: the records (`core.download`)

```kotlin
@Serializable data class DownloadRecord(
    val episodeId: String, val showId: String, val showTitle: String, val episodeTitle: String,
    val seasonNumber: Int? = null, val episodeNumber: Int? = null, val thumbnailUrl: String? = null,
    val durationSeconds: Int? = null, val availableUntil: Long? = null,
    val owners: List<String>, val addedAt: Long, val description: Boolean = false,
    val source: DownloadSource? = null, val completedAt: Long? = null, val failure: DownloadFailure? = null,
)
@Serializable data class DownloadSource(val manifestUrl: String, val hls: Boolean, val tracks: List<String>, val licence: String? = null)
enum class DownloadFailure { NETWORK, SPACE, UNAVAILABLE, REFUSED }

class DownloadStore(file: File) {
    val records: StateFlow<List<DownloadRecord>>
    fun get(episodeId: String): DownloadRecord?
    fun put(record: DownloadRecord)
    fun update(episodeId: String, change: (DownloadRecord) -> DownloadRecord)   // no-op when absent
    fun remove(episodeId: String)
}
```

Tests: written and read back by a new instance; unknown fields and an unreadable file give what can be read,
or an empty list, never a crash; two threads updating two records lose neither.

### Task 3: which tracks (`app.download.DownloadTracks`)

`fun choose(tracks: List<TrackRef>, roles: Boolean, description: Boolean): List<TrackRef>`, on
`PlaybackChoices.audio` and `subtitles`: the highest video at 720 or under (else the lowest), French and
original audio (M6+ gives its original version a plain foreign code: an `OTHER` track counts when there is no
`ORIGINAL`), the description when asked, French, hearing-impaired and forced subtitles.

### Task 4: `EpisodeDownloader` (`app.download`)

A Media3 `Downloader`. `download`: free space, resolve, prepare the tracks, save the `DownloadSource`, hand
over to Media3's own downloader. Anything that another try may fix is thrown as an `IOException` (Media3 tries
again); a final answer (`ContentUnavailableException`, a refusal) or a full disk is not, and lands in
`record.failure`. `remove`: every key of the Épisode leaves the cache, whatever the address it came from.

Tests with fakes: order of the steps; a retry resolves again; cancel during the resolution; failures
classified; removal leaves the other Épisodes alone.

### Task 5: `EpisodeDownloadService` and `Downloads`

```kotlin
class Downloads {
    val items: StateFlow<List<DownloadItem>>            // record + DownloadStatus
    fun add(profileId: String, wanted: List<DownloadRecord>): AddResult   // Added, or NoRoom(needed, free)
    fun remove(profileId: String, episodeId: String)    // the file goes with its last owner
    fun retry(episodeId: String)
    fun resumeUnfinished()                              // when the app opens, on mobile
}
sealed interface DownloadStatus { Waiting; Running(percent); Ready; Failed(reason) }
```

Silent low-importance channel, « Annuler » on the notification. One at a time, network required.

Check on an emulator then the Pixel: a short Épisode of France TV and of Arte, a cut in the middle, a kill.

Checked on 2026-12-28 on the Android 14 emulator: two France TV Épisodes in a row, a cut at 40 % then the
network back with the app hidden, a forced stop, « Réessayer », removal to an empty folder, and Arte. What
was on the disk was kept each time, and the file cut half-way plays offline from start to end.

## PR 2: licences (`feat/62-download-licences`), TF1+ and M6+

Persistent licence before the first byte; its end kept in the record; asked again at playback, and when
« Téléchargements » opens online with less than 12 h left. Refused: `REFUSED`, the action leaves this Épisode.
Signing out keeps the Téléchargements.

## PR 3: playback and deletion (`feat/62-download-playback`)

A downloaded Épisode plays from its file everywhere, network or not. It goes when watched by all its owners
(playback, marks, whole Saison, Synchro), at the end of the replay, 72 h after its download for Arte, with its
last Profil; never while it plays.

## PR 4: interface (`feat/62-download-ui`), after the mockups are approved

« Téléchargements » screen, bottom bar and rail, ⋮ menus, whole Saison, notification permission at the first
Téléchargement.

## PR 5: without network (`feat/62-offline`)

« Pas de réseau » chip on Accueil, « Pas de réseau » in the player, Épisode suivant only when downloaded.

## Closing

Checked on the Pixel on 2026-12-28 with the network cut for Replaybox alone (the phone is the PC's
network, so never the airplane mode): download from the ⋮ menus, « Téléchargements » in portrait and
landscape, the refusal for lack of room, playback of France TV, Arte, TF1+ and M6+ files, a TF1+ licence
that is over then renewed, Épisode suivant, and the file gone once its Épisode is watched.

Left for Arnaud, on the Pixel: one France TV Épisode in airplane mode.

Left to check on the box, which must not change:
- the rail: five destinations, same places, same focus;
- Accueil: its notices, an update chip, the focus after it goes;
- the Programme page: the Épisode and Saison menus, without any download action;
- the dialogs: « Quitter Replaybox ? », marking a Saison;
- the player: the « Flux indisponible » panel and its one button, Épisode suivant;
- no download service, no file under `files/downloads`.

Left to check on a tablet or an emulator: the screen, the rail with an avatar, « ta tablette ».
