package com.replaybox.core.data

import com.replaybox.core.model.Channel
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Progress
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import com.replaybox.provider.api.Provider
import kotlinx.coroutines.runBlocking

/**
 * In-memory CatalogDao for JVM tests of the cache-first logic — no Android,
 * no network (AGENTS.md).
 */
class FakeCatalogDao : CatalogDao {

    val listings = HashMap<String, Long>()
    val shows = LinkedHashMap<String, MutableList<Show>>()
    val genres = LinkedHashMap<String, MutableSet<Genre>>()
    val programs = HashMap<String, Long>()
    val seasons = LinkedHashMap<String, MutableList<Season>>()

    /** One row per Épisode id, as in Room, and what each Saison lists. */
    private val episodeRows = LinkedHashMap<String, Episode>()
    private val listedEpisodes = HashMap<String, List<Pair<String, Int?>>>()

    /** Every row, deletion traces included, keyed by (profileId, episodeId) — as stored by Room. */
    val progressRows = HashMap<Pair<String, String>, ProgressEntity>()

    /** Every pin, deletion traces included, keyed by (profileId, showId). */
    val favoriteRows = LinkedHashMap<Pair<String, String>, FavoriteEntity>()

    /** Every dismissal, keyed by (profileId, showId). */
    val dismissalRows = LinkedHashMap<Pair<String, String>, UpNextDismissalEntity>()

    override suspend fun listingAt(channelId: String): Long? = listings[channelId]

    /** id -> (firstSeenAt, firstSeenRank), mirroring RoomCatalogDao. */
    private val firstSeen = HashMap<String, Pair<Long, Int>>()

    override suspend fun putListing(channelId: String, shows: List<Show>, at: Long) {
        listings[channelId] = at
        shows.forEachIndexed { index, show -> firstSeen.putIfAbsent(show.id.value, at to index) }
        // Recency survives a refresh only while the Programme stays listed, as in RoomCatalogDao.
        val stored = this.shows[channelId].orEmpty().associate { it.id.value to it.recencyAt }
        this.shows[channelId] = shows.map {
            it.copy(recencyAt = GenreGrid.mergeRecency(stored[it.id.value], it.recencyAt))
        }.toMutableList()
        genres[channelId] = shows.flatMap { it.genres }.toMutableSet()
    }

    override suspend fun addShow(channelId: String, show: Show, at: Long) {
        val listed = shows.getOrPut(channelId) { mutableListOf() }
        if (listed.any { it.id == show.id }) return
        firstSeen.putIfAbsent(show.id.value, at to 0)
        listed += show
        genres.getOrPut(channelId) { mutableSetOf() }.addAll(show.genres)
    }

    override suspend fun householdShowIds(since: Long): Set<String> =
        favoriteRows.values.filter { it.deletedAt == null }.mapTo(HashSet()) { it.showId } +
            progressRows.values.filter { it.deletedAt == null && it.updatedAt >= since }.mapNotNull { it.showId }

    override suspend fun trackedShowIds(): Set<String> =
        householdShowIds(0) + dismissalRows.values.filter { it.deletedAt == null }.map { it.showId }

    override suspend fun moveShow(from: String, to: String, at: Long, title: String?): Boolean {
        var moved = false
        for (pin in favoriteRows.values.filter { it.showId == from && it.deletedAt == null }) {
            val there = favoriteRows[pin.profileId to to]
            if (there == null || pin.updatedAt > there.updatedAt) favoriteRows[pin.profileId to to] = pin.copy(showId = to)
            removeFavorite(pin.profileId, from, maxOf(at, pin.updatedAt))
            moved = true
        }
        for (row in dismissalRows.values.filter { it.showId == from && it.deletedAt == null }) {
            val there = dismissalRows[row.profileId to to]
            if (there == null || row.updatedAt > there.updatedAt) dismissalRows[row.profileId to to] = row.copy(showId = to)
            val gone = maxOf(at, row.updatedAt)
            dismissalRows[row.profileId to from] = row.copy(updatedAt = gone, deletedAt = gone)
            moved = true
        }
        for ((key, row) in progressRows.entries.map { it.key to it.value }) if (row.showId == from && row.deletedAt == null) {
            progressRows[key] = row.copy(showId = to, showTitle = title ?: row.showTitle)
            moved = true
        }
        seasons.remove(from)?.forEach { programs.remove(it.id.value) }
        programs.remove(from)
        return moved
    }

    override suspend fun shows(channelId: String): List<Show> =
        shows[channelId].orEmpty().map { it.copy(firstSeenAt = firstSeen[it.id.value]?.first ?: 0) }.sortedWith(
            compareByDescending<Show> { (firstSeen[it.id.value]?.first ?: 0) / 86_400_000 }
                .thenBy { firstSeen[it.id.value]?.first ?: 0 }
                .thenBy { firstSeen[it.id.value]?.second ?: 0 },
        )

    override suspend fun listedShows(ids: Collection<String>): List<com.replaybox.core.model.ChannelShow> =
        shows.keys.flatMap { channelId ->
            shows(channelId).filter { it.id.value in ids }.map { com.replaybox.core.model.ChannelShow(it, channelId) }
        }

    override suspend fun programAt(key: String): Long? = programs[key]

    override suspend fun putSeasons(showId: String, seasons: List<Season>, at: Long) {
        this.seasons[showId].orEmpty().filter { it !in seasons }.forEach { programs.remove(it.id.value) }
        this.seasons[showId] = seasons.toMutableList()
        programs[showId] = at
    }

    override suspend fun seasons(showId: String): List<Season> = seasons[showId].orEmpty()

    override suspend fun putEpisodes(seasonId: String, episodes: List<Episode>, at: Long) {
        listedEpisodes[seasonId] = episodes.map { it.id.value to it.number }
        for (episode in episodes) episodeRows[episode.id.value] = episode
        episodeRows.keys.retainAll(listedEpisodes.values.flatten().mapTo(HashSet()) { it.first })
        programs[seasonId] = at
    }

    override suspend fun episodes(seasonId: String): List<Episode> =
        listedEpisodes[seasonId].orEmpty().mapNotNull { (id, number) -> episodeRows[id]?.copy(number = number) }
            .map { if (it.seasonId == null) it else it.copy(seasonId = SeasonId(seasonId)) }

    override suspend fun episodesById(episodeIds: List<String>): List<Episode> {
        val wanted = episodeIds.toSet()
        return episodeRows.values.filter { it.id.value in wanted }
    }

    /** Writes of Progression rows: each is one invalidation of the table for the screens and the Sync. */
    var progressWrites = 0

    override suspend fun putProgress(progress: ProgressEntity) {
        progressWrites++
        progressRows[progress.profileId to progress.episodeId] = progress.copy(deletedAt = null)
    }

    private fun liveProgress(profileId: String) =
        progressRows.values.filter { it.profileId == profileId && it.deletedAt == null }

    override suspend fun progress(profileId: String, episodeId: String): ProgressEntity? =
        progressRows[profileId to episodeId]?.takeIf { it.deletedAt == null }

    override suspend fun progressChangedAt(profileId: String, episodeId: String): Long? =
        progressRows[profileId to episodeId]?.updatedAt

    override suspend fun putProgress(rows: List<ProgressEntity>) {
        progressWrites++
        for (row in rows) progressRows[row.profileId to row.episodeId] = row.copy(deletedAt = null)
    }

    override suspend fun unfinishedProgress(profileId: String, limit: Int): List<ProgressEntity> =
        liveProgress(profileId)
            .filter { ResumePolicy.resumeAt(Progress(EpisodeId(it.episodeId), it.positionSeconds, it.updatedAt), it.durationSeconds) != null }
            .sortedByDescending { it.updatedAt }
            .take(limit)

    override suspend fun deleteProgress(profileId: String, episodeIds: List<String>, at: Long) {
        progressWrites++
        for (id in episodeIds) {
            val key = profileId to id
            progressRows[key]?.takeIf { it.deletedAt == null }?.let { progressRows[key] = it.copy(updatedAt = at, deletedAt = at) }
        }
    }

    override suspend fun deleteProgress(profileId: String, episodeId: String, at: Long) {
        progressWrites++
        val key = profileId to episodeId
        progressRows[key]?.takeIf { it.deletedAt == null }?.let { progressRows[key] = it.copy(updatedAt = at, deletedAt = at) }
    }

    override suspend fun progressOfShow(profileId: String, showId: String): List<ProgressEntity> =
        liveProgress(profileId).filter { it.showId == showId }.sortedByDescending { it.updatedAt }

    override suspend fun progressFor(profileId: String, episodeIds: List<String>): List<ProgressEntity> =
        episodeIds.mapNotNull { progress(profileId, it) }

    override suspend fun putFavorite(profileId: String, showId: String, at: Long) {
        favoriteRows[profileId to showId] = FavoriteEntity(profileId, showId, addedAt = at, updatedAt = at)
    }

    override suspend fun removeFavorite(profileId: String, showId: String, at: Long) {
        val key = profileId to showId
        favoriteRows[key]?.takeIf { it.deletedAt == null }?.let { favoriteRows[key] = it.copy(updatedAt = at, deletedAt = at) }
    }

    /** First pin first (insertion order, as this fake always did; Room sorts by addedAt). */
    override suspend fun favoriteIds(profileId: String): List<String> =
        favoriteRows.values.filter { it.profileId == profileId && it.deletedAt == null }.map { it.showId }

    override suspend fun putDismissal(profileId: String, showId: String, episodeId: String, at: Long) {
        dismissalRows[profileId to showId] = UpNextDismissalEntity(profileId, showId, episodeId, updatedAt = at)
    }

    override suspend fun dismissals(profileId: String): Map<String, String> =
        dismissalRows.values.filter { it.profileId == profileId && it.deletedAt == null }
            .associate { it.showId to it.episodeId }
}

/** Deterministic Provider double recording its calls. */
class FakeProvider(
    override val channel: Channel = Channel("test", "Test"),
    private val showsResult: List<Show> = emptyList(),
    private val showsError: Exception? = null,
    private val seasonsResult: List<Season> = emptyList(),
    private val seasonsError: Exception? = null,
    private val episodesResult: List<Episode> = emptyList(),
    private val episodesError: Exception? = null,
    private val searchError: Exception? = null,
    private val streamError: Exception? = null,
    override val listingMaxAgeMs: Long = 0,
    override val listsRecentOnly: Boolean = false,
    override val keepsUnlistedPins: Boolean = listsRecentOnly,
    /** [homeOf] by Programme id; this Chaîne for the others. */
    private val homes: Map<String, String> = emptyMap(),
    override val searchesRemotely: Boolean = false,
    private val complete: Boolean = true,
    /** What [refineListing] gives, when the test wants one. */
    private val refined: List<Show>? = null,
    /** Old Programme id to the one it goes by now. */
    private val moved: Map<String, String> = emptyMap(),
    private val showResult: Show? = null,
    /** [knownTitle] by Programme id. */
    private val titles: Map<String, String> = emptyMap(),
    private val sameShow: (ShowId, ShowId) -> Boolean = { a, b -> a == b },
    /** [unlistedId] by the id on air. */
    private val unlisted: Map<String, String> = emptyMap(),
) : Provider {

    override fun isSameShow(a: ShowId, b: ShowId) = sameShow(a, b)

    override suspend fun unlistedId(show: ShowId) = unlisted[show.value]?.let(::ShowId)

    var showCalls = 0

    override fun homeOf(show: ShowId): String = homes[show.value] ?: channel.id

    override suspend fun listing() = com.replaybox.provider.api.Listing(shows(null), complete)

    override suspend fun refineListing() = refined?.let { com.replaybox.provider.api.Listing(it, complete) }

    override suspend fun currentId(show: ShowId) = moved[show.value]?.let(::ShowId) ?: show

    override suspend fun knownTitle(show: ShowId): String? = titles[show.value]

    override suspend fun show(id: ShowId): Show? {
        showCalls += 1
        return showResult
    }

    var showsCalls = 0
    var seasonsCalls = 0
    var episodesCalls = 0
    var streamCalls = 0
    var searchCalls = 0

    override suspend fun shows(genre: Genre?): List<Show> {
        showsCalls += 1
        showsError?.let { throw it }
        return if (genre == null) showsResult else showsResult.filter { genre in it.genres }
    }

    override suspend fun seasons(show: ShowId): List<Season> {
        seasonsCalls += 1
        seasonsError?.let { throw it }
        return seasonsResult
    }

    override suspend fun episodes(season: SeasonId?): List<Episode> {
        episodesCalls += 1
        episodesError?.let { throw it }
        return episodesResult
    }

    override suspend fun search(query: String): List<Show> {
        searchCalls += 1
        searchError?.let { throw it }
        return showsResult.filter { it.title.contains(query, ignoreCase = true) }
    }

    override suspend fun stream(episode: EpisodeId): Stream {
        streamCalls += 1
        streamError?.let { throw it }
        return Stream("https://cdn/test.mpd", com.replaybox.core.model.StreamType.DASH)
    }
}

fun show(id: String, title: String, vararg genres: Genre): Show =
    Show(ShowId(id), title, null, null, genres.toSet())

fun episode(id: String, seasonId: String): Episode =
    Episode(EpisodeId(id), SeasonId(seasonId), id, null, null, null, null)

fun <T> blocking(body: suspend () -> T): T = runBlocking { body() }
