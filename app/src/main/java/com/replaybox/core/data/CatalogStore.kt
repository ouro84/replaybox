package com.replaybox.core.data

import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.EpisodeProgress
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Genres
import com.replaybox.core.model.ChannelShow
import com.replaybox.core.model.Progress
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.ResumeItem
import com.replaybox.core.model.Season
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Titles
import com.replaybox.core.model.UpNextItem
import com.replaybox.core.profile.Profiles
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.replaybox.provider.api.BackgroundWork
import com.replaybox.provider.api.CachedProvider
import com.replaybox.provider.api.Listing
import com.replaybox.provider.api.Provider
import com.replaybox.provider.api.UnreachableException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

/**
 * Cache-first catalog (ADR 0002): listings and program pages are served from
 * Room with a 12 h TTL and refreshed in the background at startup, Home rows
 * first. When a Provider is down, the stale cache is served and the row is
 * marked with its date instead of failing the evening. Flux resolution is
 * never cached — signed manifests stay live.
 */
class CatalogStore(
    private val dao: CatalogDao,
    /**
     * The current Profile (ProfileRepository.currentId in the app): its Progress, pins and
     * « À suivre » dismissals are the ones every call reads and writes. The catalogue is shared.
     */
    private val currentProfileId: suspend () -> String = { Profiles.FOYER_ID },
    /** Whether a Profile is still live (ProfileRepository.isLive): late playhead writes for a deleted one are dropped. */
    private val isLiveProfile: suspend (String) -> Boolean = { true },
    /**
     * Where the listing pass of a Chaîne whose calls must stay few runs (the app's scope): leaving
     * Home does not lose what it already asked. Null: in the caller, as for the other Chaînes.
     */
    private val passScope: CoroutineScope? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private val _updates = MutableStateFlow(0)

    /** Ticks after every successful store write so the UI can re-compose. */
    val updates: StateFlow<Int> get() = _updates

    /**
     * The current Profile changed (ProfileRepository): ticks [updates] so every screen keyed on
     * it reloads that Profile's Progress, pins and « À suivre ».
     */
    fun profileSwitched() = tick()

    /**
     * A Sync wrote Progress, pins or « À suivre » dismissals: ticks [updates] so every screen
     * reloads them. Nothing here caches them.
     */
    fun syncApplied() = tick()

    suspend fun shows(provider: Provider, genre: Genre?): List<Show> {
        val channel = provider.channel.id
        val fresh = dao.listingAt(channel)?.let { clock() - it < TTL_MS } == true
        if (!fresh) {
            try {
                val listing = provider.listing()
                val fetched = listingWrites.withLock {
                    withHousehold(provider, listing).also {
                        dao.putListing(channel, it, clock())
                        forget(channel)
                    }
                }
                tick()
                return filter(fetched.map(Genres::canonical), genre)
            } catch (error: Exception) {
                val cached = listing(channel)
                if (cached.isEmpty()) throw error
                return filter(cached, genre)
            }
        }
        return filter(listing(channel), genre)
    }

    suspend fun seasons(provider: Provider, show: ShowId): List<Season> {
        val fresh = dao.programAt(show.value)?.let { clock() - it < TTL_MS } == true
        if (fresh) return dao.seasons(show.value)
        return try {
            val fetched = provider.network().seasons(show)
            dao.putSeasons(show.value, fetched, clock())
            tick()
            fetched
        } catch (error: Exception) {
            val cached = dao.seasons(show.value)
            if (cached.isEmpty()) throw error
            cached
        }
    }

    /**
     * Épisodes of a Saison, cache-first. Épisodes whose known end of availability
     * is past are left out (ROADMAP §M4): a 12 h cache would otherwise list them.
     * Listed by ascending Épisode number: TF1 returns a batch upload in no
     * particular order. The sort is stable and unnumbered Épisodes go last, so
     * a Saison without numbers (news, magazines) keeps the broadcaster's order.
     * Without a Saison the list spans several, so it is left as the Provider gave it.
     */
    suspend fun episodes(provider: Provider, season: SeasonId?): List<Episode> {
        val episodes = loadEpisodes(provider, season)
        return if (season == null) episodes.withoutExpired() else episodes.asListed()
    }

    private fun List<Episode>.asListed() = withoutExpired().sortedWith(compareBy(nullsLast()) { it.number })

    /** [onFailure]: the network did not answer, whether the cache then does or not. */
    private suspend fun loadEpisodes(provider: Provider, season: SeasonId?, onFailure: () -> Unit = {}): List<Episode> {
        if (season == null) return provider.network().episodes(null)
        val fresh = dao.programAt(season.value)?.let { clock() - it < TTL_MS } == true
        if (fresh) return dao.episodes(season.value)
        return try {
            val fetched = provider.network().episodes(season)
            dao.putEpisodes(season.value, fetched, clock())
            tick()
            fetched
        } catch (error: Exception) {
            onFailure()
            val cached = dao.episodes(season.value)
            if (cached.isEmpty()) throw error
            cached
        }
    }

    /** The network side of a cache-first Provider: this store is the cache. */
    private fun Provider.network(): Provider = (this as? CachedProvider)?.origin ?: this

    private fun now(): Instant = Instant.ofEpochMilli(clock())

    private fun List<Episode>.withoutExpired(): List<Episode> {
        val now = now()
        return filterNot { FreshnessPolicy.isExpired(it, now) }
    }

    /**
     * Forced background refresh of the Home listings (startup priority,
     * ADR 0002). A failing Chaîne is skipped — the evening never blocks on
     * the network; its stale date surfaces in the Home banner instead.
     * Returns how many Chaînes failed, so an empty Home can tell « offline »
     * from « nothing listed » (decision Round 8 Q4). Santé: each Chaîne's
     * `origin.shows` goes through its HealthTrackingProvider, which records
     * the outcome per Chaîne; LocalHealthStore reports the group KO while any
     * Chaîne failed its latest pass.
     *
     * A Chaîne whose listing is younger than its [Provider.listingMaxAgeMs] is left alone, not a
     * failure (Arte, whose calls must stay few); the default, 0, refreshes at every launch.
     */
    suspend fun refreshListings(providers: List<Provider>): Int {
        var failed = 0
        for (provider in providers) {
            if (isRecentEnough(provider)) continue
            if (!(if (provider.listingMaxAgeMs > 0) sharedPass(provider) else refreshListing(provider))) failed += 1
        }
        // No write happened for the failed Chaînes: tick once so Home re-reads the stale notice.
        if (failed > 0) tick()
        return failed
    }

    private suspend fun refreshListing(provider: Provider): Boolean = try {
        // A cache-first Provider would serve the fresh cache: go to its network side.
        val source = provider.network()
        store(source, source.listing())
        unreachable.remove(provider.channel.id)
        true
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (_: Exception) {
        // Degraded mode: keep serving the cache.
        unreachable.add(provider.channel.id)
        false
    }

    private suspend fun store(source: Provider, listing: Listing) {
        followMoves(source)
        listingWrites.withLock {
            dao.putListing(source.channel.id, withHousehold(source, listing), clock())
            forget(source.channel.id)
        }
        tick()
    }

    private val passes = HashMap<String, Deferred<Boolean>>()
    private val passesLock = Mutex()

    /**
     * [refreshListing] in [passScope], one at a time per Chaîne: a caller arriving meanwhile waits
     * for the same pass. Answers once the listing is stored; [Provider.refineListing] follows on
     * its own, so its questions hold up nobody.
     */
    private suspend fun sharedPass(provider: Provider): Boolean {
        val scope = passScope ?: return refreshListing(provider).also { if (it) refine(provider.network()) }
        val pass = passesLock.withLock {
            passes[provider.channel.id]?.takeIf { it.isActive } ?: scope.async {
                refreshListing(provider).also { if (it) scope.launch { refine(provider.network()) } }
            }.also { passes[provider.channel.id] = it }
        }
        return pass.await()
    }

    private suspend fun refine(source: Provider) {
        val refined = loadOrNull { source.refineListing() } ?: return
        store(source, refined)
    }

    /** Moves what the household keeps under ids [source] has since replaced ([Provider.currentId]). */
    private suspend fun followMoves(source: Provider) {
        for (id in dao.trackedShowIds()) {
            val current = source.currentId(ShowId(id))
            if (current.value != id) move(source, ShowId(id), current)
        }
    }

    private suspend fun move(source: Provider, from: ShowId, to: ShowId) {
        // The new Programme needs a listed row: the old one's, until a listing holds it.
        val channel = source.channel.id
        val listed = listing(channel)
        val title = source.knownTitle(to)
        if (dao.listingAt(channel) != null && listed.none { it.id == to }) {
            listed.firstOrNull { it.id == from }?.let { remember(channel, it.copy(id = to, title = title ?: it.title)) }
        }
        if (dao.moveShow(from.value, to.value, clock(), title)) tick()
    }

    /**
     * The id the page of [show] works with from now on (page, pin, Progress): the one its Chaîne
     * gives it, everything saved under the older one moved along.
     */
    suspend fun currentShow(provider: Provider, show: ShowId): ShowId {
        val current = provider.currentId(show)
        if (current != show) move(provider.network(), show, current)
        return current
    }

    /** The Chaînes one background pass found without a network: their other Programmes are not tried. */
    private class CutOff {
        private val channels: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        operator fun contains(provider: Provider) = provider.channel.id in channels

        /** [load], or null when it fails. */
        suspend fun <T> tryRead(provider: Provider, load: suspend () -> T): T? = try {
            load()
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: UnreachableException) {
            channels += provider.channel.id
            null
        } catch (_: Exception) {
            null
        }
    }

    /** After a Sync: what the other devices saved, made to show here ([followHousehold], [readMissingPins]). */
    suspend fun adoptHousehold(
        channelIds: List<String>,
        unlisted: Set<String> = emptySet(),
        providerFor: (ShowId) -> Provider,
    ): Unit = withContext(BackgroundWork) {
        val profile = profile()
        followHousehold(providerFor)
        readMissingPins(profile, channelIds, unlisted, providerFor)
    }

    /** Pins and Progress another device saved under an older id move. No request. */
    private suspend fun followHousehold(providerFor: (ShowId) -> Provider) {
        for (id in dao.trackedShowIds().map(::ShowId)) {
            val provider = providerFor(id)
            if (provider.listsRecentOnly) currentShow(provider, id)
        }
    }

    /** One reader at a time: a Sync during a visit to Home finds the pins the visit read. */
    private val missingPinsLock = Mutex()

    /** Pins whose page is gone or failed, and until when to leave them alone: a visit to Home does not ask each time. */
    private val restingPins = HashMap<ShowId, Long>()

    /**
     * A pinned Programme that no listing holds, on a Chaîne that [Provider.keepsUnlistedPins], is
     * read once from its own page, or it would never show. Answers the ones found. [unlisted]: Chaînes
     * whose pins show too, though nothing reads their listing now (the regions not chosen).
     */
    private suspend fun readMissingPins(
        profile: String,
        channelIds: List<String>,
        unlisted: Set<String>,
        providerFor: (ShowId) -> Provider,
        cutOff: CutOff = CutOff(),
    ): Set<ShowId> = missingPinsLock.withLock {
        val found = LinkedHashSet<ShowId>()
        val pins = dao.favoriteIds(profile)
        val listed = listedByIds(pins, channelIds + unlisted).keys
        for (id in pins.filter { it !in listed }.map(::ShowId)) {
            val provider = providerFor(id)
            val channel = provider.homeOf(id)
            if (!provider.keepsUnlistedPins) continue
            // Before the first listing, wait for it: it usually holds the pin.
            if (channel in channelIds) {
                if (dao.listingAt(channel) == null) continue
            } else if (channel !in unlisted) {
                continue
            }
            if (provider in cutOff || restingPins[id]?.let { clock() < it } == true) continue
            cutOff.tryRead(provider) { pinnedPage(provider, id) }?.let {
                // Kept with its Genres where a pin that left the listing keeps them ([withHousehold]).
                remember(channel, it, keepGenres = !provider.listsRecentOnly)
                // Its page may just have told that it goes by another id.
                found += currentShow(provider, id)
                tick()
            }
        }
        found
    }

    /** Without a network nothing was asked: the next visit may try again. */
    private suspend fun pinnedPage(provider: Provider, id: ShowId): Show? {
        val page = try {
            provider.network().show(id)
        } catch (error: Exception) {
            if (error !is kotlinx.coroutines.CancellationException && error !is UnreachableException) {
                restingPins[id] = clock() + FAILED_PIN_MS
            }
            throw error
        }
        if (page == null) restingPins[id] = clock() + TTL_MS
        return page
    }

    private suspend fun isRecentEnough(provider: Provider): Boolean {
        val maxAge = provider.listingMaxAgeMs
        if (maxAge <= 0) return false
        val at = dao.listingAt(provider.channel.id) ?: return false
        return clock() - at in 0 until maxAge
    }

    /**
     * [fetched], plus the Programmes of a [Provider.listsRecentOnly] Chaîne that the household
     * pinned or watched lately and that left the recent pages: from the cache, no request.
     * Without them a pin would vanish from Favoris and « À suivre » after a few weeks. They keep
     * no Genre: the rails and grids show what the Chaîne lists now, so an Arte family pinned
     * before its collection was known never sits there beside that collection.
     *
     * A Chaîne that only [Provider.keepsUnlistedPins] keeps its pins, and them alone. They keep their
     * Genres: another of its Chaînes may list the same Programme, and both share them.
     *
     * After an incomplete listing, everything listed before stays as it was: a Programme is never
     * dropped because its page failed. The next complete one sorts them out.
     */
    private suspend fun withHousehold(provider: Provider, listing: Listing): List<Show> {
        val fetched = listing.shows
        if (!provider.keepsUnlistedPins && listing.complete) return fetched
        val kept = when {
            provider.listsRecentOnly -> dao.householdShowIds(since = clock() - HOUSEHOLD_KEEP_MS)
            // No Progression is that recent: the pins alone.
            provider.keepsUnlistedPins -> dao.householdShowIds(since = Long.MAX_VALUE)
            else -> emptySet()
        }
        val listed = fetched.mapTo(HashSet()) { it.id }
        val before = dao.shows(provider.channel.id)
            .map { show ->
                val id = provider.currentId(show.id)
                if (id == show.id) show else show.copy(id = id, title = provider.knownTitle(id) ?: show.title)
            }
            .distinctBy { it.id }
            .filter { it.id !in listed }
        return fetched + before.mapNotNull { show ->
            when {
                !listing.complete -> show
                show.id.value in kept -> if (provider.listsRecentOnly) show.copy(genres = emptySet()) else show
                else -> null
            }
        }
    }

    /**
     * [show], found by a remote search on [channelId], is being opened: its page reads art,
     * synopsis and Chaîne from the listing, and so do pins. The next refresh drops it again
     * unless the household pinned or watched it. Without Genres, like the other rows the Chaîne
     * does not list now: opening a result must not put it at the front of its Home rail. No
     * tick: nothing on screen changes yet.
     */
    suspend fun remember(channelId: String, show: Show, keepGenres: Boolean = false): Unit = listingWrites.withLock {
        if (listing(channelId).any { it.id == show.id }) return@withLock
        dao.addShow(channelId, if (keepGenres) show else show.copy(genres = emptySet()), clock())
        forget(channelId)
    }

    /** A refresh replaces a whole listing: a row added since it read the old one would be lost. */
    private val listingWrites = Mutex()

    /**
     * Chaînes whose latest listing refresh in this process failed (ADR 0002: only these are
     * marked « injoignable »). A Chaîne not refreshed yet is not in it: issue #77, the notice
     * used to name every source unreachable while the startup refresh was still running.
     */
    private val unreachable: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun unreachableChannels(): Set<String> = unreachable.toSet()

    /** The Programme listed as [id] on [channelIds], else the first one that [isIt]. Cache only. */
    suspend fun listedShow(channelIds: List<String>, id: ShowId, isIt: (ShowId) -> Boolean): Show? {
        var other: Show? = null
        for (channel in channelIds) {
            for (show in listing(channel)) {
                if (show.id == id) return show
                if (other == null && isIt(show.id)) other = show
            }
        }
        return other
    }

    /**
     * The only Épisode of [show] that [isIt], from the cache, then from the network unless the whole
     * page of the Programme was read less than [maxAgeMs] ago. Null when there is none, or several.
     * Always [BackgroundWork]: it is never what the viewer waits for.
     */
    suspend fun findEpisode(provider: Provider, show: ShowId, maxAgeMs: Long, isIt: (Episode) -> Boolean): Episode? {
        suspend fun cached() = dao.seasons(show.value).flatMap { dao.episodes(it.id.value) }.filter(isIt).distinctBy { it.id }
        val known = cached()
        if (known.isNotEmpty()) return known.singleOrNull()
        // A Saison never opened on the Programme page has no date: the page was not read whole.
        val readAt = (listOf(show.value) + dao.seasons(show.value).map { it.id.value }).map { dao.programAt(it) }
        if (readAt.all { it != null && clock() - it in 0 until maxAgeMs }) return null
        withContext(BackgroundWork) { readProgramme(provider.network(), show) }
        return cached().singleOrNull()
    }

    /** Freshness of a Chaîne listing, for the dated degraded-mode banner. */
    suspend fun listingAt(channelId: String): Long? = dao.listingAt(channelId)

    /**
     * Local search over the cached listings of the given Chaînes (SPEC
     * §Recherche: France TV has no discovered search route — its search is a
     * cache filter by normalized title). Cache-only: what was never listed
     * cannot be found. On the Chaînes of [listedOnly], rows without a Genre are left out: the
     * household's own, which the Chaîne no longer lists ([withHousehold]).
     */
    suspend fun searchShows(channelIds: List<String>, query: String, listedOnly: Set<String> = emptySet()): List<Show> {
        val wanted = Titles.normalize(query)
        if (wanted.isEmpty()) return emptyList()
        val matches = LinkedHashMap<String, Show>()
        // The next letter cancels this search: thousands of titles would otherwise be read for nothing.
        val context = currentCoroutineContext()
        for (channelId in channelIds) {
            for (show in listing(channelId)) {
                context.ensureActive()
                if (channelId in listedOnly && show.genres.isEmpty()) continue
                if (Titles.normalize(show.title).contains(wanted)) {
                    matches.putIfAbsent(show.id.value, show)
                }
            }
        }
        return SearchRanking.rank(query, matches.values.toList()) { context.ensureActive() }
    }

    private fun tick() {
        _updates.value = _updates.value + 1
    }

    /**
     * Per-Chaîne memo of the cached listing: the TF1 Index holds ~2900
     * Programmes and every Home / search read would otherwise reload them
     * from Room. An entry is valid only for the listing date it was read
     * at, and every write through this store drops it. Genres go through
     * [Genres.canonical] on read, so a listing stored before a Genre rule
     * changed follows the new rule without waiting for a crawl.
     */
    private val listingMemo = HashMap<String, Pair<Long, List<Show>>>()
    private val listingMutex = Mutex()

    private suspend fun listing(channelId: String): List<Show> {
        val at = dao.listingAt(channelId)
        listingMutex.withLock {
            listingMemo[channelId]?.takeIf { at != null && it.first == at }?.let { return it.second }
        }
        val shows = dao.shows(channelId).map(Genres::canonical)
        if (at != null) listingMutex.withLock { listingMemo[channelId] = at to shows }
        return shows
    }

    private suspend fun forget(channelId: String) {
        listingMutex.withLock { listingMemo.remove(channelId) }
        coversMemo = null
    }

    // ---- Progress of the current Profile (leaves the device only through the Sync, ADR 0003) ----

    /**
     * Saves the playhead. A null [context] keeps the Programme context an
     * earlier save recorded, so a context-less caller never orphans the row
     * from the "Reprendre" rail. [profileId] is the Profile that watched
     * (captured when the player opened; null = the current one): a write for
     * a Profile deleted meanwhile is dropped, so no row outlives its tombstone.
     */
    suspend fun saveProgress(
        episodeId: EpisodeId,
        positionSeconds: Long,
        durationSeconds: Int?,
        context: ProgressContext? = null,
        profileId: String? = null,
    ) {
        if (positionSeconds <= 0) return
        if (profileId != null && !isLiveProfile(profileId)) return
        val profile = profileId ?: profile()
        val previous = if (context == null) dao.progress(profile, episodeId.value) else null
        dao.putProgress(
            ProgressEntity(
                profileId = profile,
                episodeId = episodeId.value,
                positionSeconds = positionSeconds,
                durationSeconds = durationSeconds,
                updatedAt = clock(),
                showId = context?.showId?.value ?: previous?.showId,
                showTitle = context?.showTitle ?: previous?.showTitle,
                episodeTitle = context?.episodeTitle ?: previous?.episodeTitle,
                thumbnailUrl = context?.thumbnailUrl ?: previous?.thumbnailUrl,
            ),
        )
        tick()
    }

    /**
     * The Home "Reprendre" rail: one card per Programme (its newest
     * unfinished Épisode), most recent first, finished Épisodes and rows without a
     * Programme context left out (ResumePolicy). Art and Chaîne come from the
     * cached listings of [channelIds] when the Programme is still listed.
     * The end of availability comes from the episodes cache (no network):
     * an expired Épisode leaves the rail, its Progression stays stored, and an
     * Épisode missing from that cache carries no end and never expires here.
     */
    suspend fun continueWatching(channelIds: List<String>, limit: Int = RESUME_LIMIT): List<ResumeItem> =
        continueWatching(profile(), channelIds, limit) { true }

    private suspend fun continueWatching(
        profile: String,
        channelIds: List<String>,
        limit: Int,
        playsHere: (EpisodeId) -> Boolean,
    ): List<ResumeItem> {
        val rows = dao.unfinishedProgress(profile, RESUME_SCAN)
        val listed = listedByIds(rows.mapNotNull { it.showId }, channelIds)
        val ends = availabilityEnds(rows.map { it.episodeId })
        val now = now()
        val seenShows = HashSet<String>()
        val items = ArrayList<ResumeItem>()
        for (row in rows) {
            val showId = row.showId ?: continue
            if (showId in seenShows || !playsHere(EpisodeId(row.episodeId))) continue
            val progress = Progress(EpisodeId(row.episodeId), row.positionSeconds, row.updatedAt)
            // A finished or expired row does not claim its Programme: an older
            // unfinished Épisode still resumes (same rule as the Programme page hero).
            if (ResumePolicy.resumeAt(progress, row.durationSeconds) == null) continue
            val availableUntil = ends[row.episodeId]
            if (availableUntil?.isBefore(now) == true) continue
            seenShows.add(showId)
            val listing = listed[showId]
            items += ResumeItem(
                episodeId = EpisodeId(row.episodeId),
                showId = ShowId(showId),
                showTitle = row.showTitle ?: listing?.show?.title.orEmpty(),
                episodeTitle = row.episodeTitle.orEmpty(),
                thumbnailUrl = row.thumbnailUrl ?: listing?.show?.backdropUrl,
                backdropUrl = listing?.show?.backdropUrl ?: row.thumbnailUrl,
                channelId = listing?.channelId,
                positionSeconds = row.positionSeconds,
                durationSeconds = row.durationSeconds,
                updatedAtEpochMs = row.updatedAt,
                availableUntil = availableUntil,
            )
            if (items.size >= limit) break
        }
        return items
    }

    /** Known ends of availability of these Épisodes, from the episodes cache only. */
    private suspend fun availabilityEnds(episodeIds: List<String>): Map<String, Instant> {
        if (episodeIds.isEmpty()) return emptyMap()
        return dao.episodesById(episodeIds)
            .mapNotNull { episode -> episode.availableUntil?.let { episode.id.value to it } }
            .toMap()
    }

    /**
     * « Retirer de la liste ». An Épisode in progress forgets its playhead; either way the
     * Épisode is recorded as dismissed for its Programme, so a pinned Programme does not offer
     * that same Épisode again (UpNextPolicy). A newer candidate Épisode shows again.
     */
    suspend fun removeFromUpNext(item: UpNextItem) {
        val profile = profile()
        val at = clock()
        if (item is UpNextItem.InProgress) dao.deleteProgress(profile, item.episodeId.value, at)
        dao.putDismissal(profile, item.showId.value, item.episodeId.value, at)
        tick()
    }

    /**
     * The Home « À suivre » rail (ROADMAP §M4): the Épisodes in progress ([continueWatching])
     * plus, for each pinned Programme listed on [channelIds] without one, the new Épisode it
     * offers (UpNextPolicy), from the cache only: [refreshPinned] keeps it current. Expired
     * and dismissed Épisodes are left out; newest event first, one card per Programme.
     * An Épisode in progress that [playsHere] refuses is left out too, its Progression stays stored.
     */
    suspend fun upNext(
        channelIds: List<String>,
        limit: Int = RESUME_LIMIT,
        playsHere: (EpisodeId) -> Boolean = { true },
    ): List<UpNextItem> {
        val profile = profile()
        val inProgress = continueWatching(profile, channelIds, limit, playsHere).map { UpNextItem.InProgress(it) }
        val claimed = inProgress.mapTo(HashSet()) { it.showId }
        val now = now()
        val fresh = favoriteChannelShows(profile, channelIds).filter { it.show.id !in claimed }.mapNotNull { entry ->
            val seasons = dao.seasons(entry.show.id.value)
            if (seasons.isEmpty()) return@mapNotNull null
            val episodesBySeason = seasons.associate { it.id to dao.episodes(it.id.value) }
            val watched = watchedAmong(profile, episodesBySeason.values.flatten())
            val offered = UpNextPolicy.candidate(seasons, episodesBySeason, watched, now) ?: return@mapNotNull null
            UpNextItem.NewEpisode(
                showId = entry.show.id,
                showTitle = entry.show.title,
                episode = offered.episode,
                seasonNumber = offered.season?.number,
                backdropUrl = entry.show.backdropUrl ?: entry.show.posterUrl,
                channelId = entry.channelId,
                sortAtEpochMs = UpNextPolicy.eventAt(offered.episode)?.toEpochMilli() ?: 0L,
            )
        }
        return UpNextPolicy.merge(inProgress, fresh, dao.dismissals(profile), limit)
    }

    /**
     * Background refresh of the pinned Programmes listed on [channelIds], or kept on [unlisted]
     * (ROADMAP §M4), when Home opens: each one whose Saisons cache is older than [TTL_MS] (or absent) refetches
     * its Saisons and every Saison's Épisodes from the network side of [providerFor] (one
     * crawl per Programme, ProgrammeMemo), [parallelism] Programmes at a time, one store tick
     * per Programme. The ones read longest ago go first, so that a Chaîne whose calls are capped
     * gets round to all of them; those Chaînes come last, one Programme at a time (a read cut by
     * the cap is lost, so no two are under way), and so do the pins no listing holds
     * ([readMissingPins]): a slow Arte holds up nobody. A failure keeps the cache silently;
     * without a network, a Chaîne that says so ([UnreachableException]) is left at its first Programme.
     * Returns how many were refreshed.
     */
    suspend fun refreshPinned(
        channelIds: List<String>,
        providerFor: (ShowId) -> Provider,
        parallelism: Int = PINNED_PARALLELISM,
        unlisted: Set<String> = emptySet(),
    ): Int = withContext(BackgroundWork) {
        val profile = profile()
        followHousehold(providerFor)
        val cutOff = CutOff()
        val refreshed = refreshStale(favoriteChannelShows(profile, channelIds + unlisted).map { it.show.id }, providerFor, parallelism, cutOff)
        // Their page is in their Provider's memory by now.
        refreshed + refreshStale(readMissingPins(profile, channelIds, unlisted, providerFor, cutOff), providerFor, parallelism, cutOff)
    }

    private suspend fun refreshStale(
        shows: Collection<ShowId>,
        providerFor: (ShowId) -> Provider,
        parallelism: Int,
        cutOff: CutOff,
    ): Int {
        val stale = shows.map { it to dao.programAt(it.value) }
            .filter { (_, at) -> at == null || clock() - at >= TTL_MS }
            .sortedBy { (_, at) -> at ?: Long.MIN_VALUE }
            .map { it.first }
        val (capped, others) = stale.partition { providerFor(it).listingMaxAgeMs > 0 }
        val gate = Semaphore(parallelism)
        val refreshed = coroutineScope {
            others.map { id -> async { gate.withPermit { refreshProgramme(providerFor(id), id, cutOff) } } }
                .awaitAll()
                .count { it }
        }
        return refreshed + capped.count { refreshProgramme(providerFor(it), it, cutOff) }
    }

    private suspend fun refreshProgramme(provider: Provider, showId: ShowId, cutOff: CutOff): Boolean {
        if (provider in cutOff) return false
        return cutOff.tryRead(provider) { readProgramme(provider.network(), showId) } != null
    }

    private suspend fun readProgramme(provider: Provider, showId: ShowId) {
        val seasons = provider.seasons(showId)
        val episodes = seasons.map { it to provider.episodes(it.id) }
        val at = clock()
        dao.putSeasons(showId.value, seasons, at)
        for ((season, listed) in episodes) dao.putEpisodes(season.id.value, listed, at)
        tick()
    }

    /**
     * Épisode suivant of [current] in Programme [showId] (NextEpisodePolicy): the next one in
     * its numbered Saison, else the first of the following numbered Saison. Saisons and
     * Épisodes are read cache-first, the following Saison only when needed, so the player
     * calls this while the Épisode plays and the panel never waits on the network. Null for
     * an unnumbered Saison, after the last Saison, or when nothing can be loaded.
     */
    suspend fun nextEpisode(provider: Provider, showId: ShowId, current: EpisodeId): SeasonEpisode? {
        val seasons = loadOrNull { seasons(provider, showId) } ?: return null
        val numbered = NextEpisodePolicy.numberedSeasons(seasons)
        if (numbered.isEmpty()) return null
        val cachedSeason = dao.episodesById(listOf(current.value)).firstOrNull()?.seasonId
        if (cachedSeason != null && seasons.any { it.id == cachedSeason } && numbered.none { it.id == cachedSeason }) {
            return null // An Épisode of an unnumbered Saison: no « next ».
        }
        var index = numbered.indexOfFirst { it.id == cachedSeason }
        var queue: List<Episode> = emptyList()
        if (index >= 0) {
            queue = NextEpisodePolicy.playOrder(loadOrNull { episodes(provider, numbered[index].id) }.orEmpty())
        } else {
            // Not cached yet: look for it Saison by Saison.
            for ((i, season) in numbered.withIndex()) {
                val listed = loadOrNull { episodes(provider, season.id) }.orEmpty()
                if (listed.any { it.id == current }) {
                    index = i
                    queue = NextEpisodePolicy.playOrder(listed)
                    break
                }
            }
        }
        if (index < 0 || queue.none { it.id == current }) return null
        NextEpisodePolicy.next(queue, current)?.let { return SeasonEpisode(it, numbered[index]) }
        for (season in numbered.drop(index + 1)) {
            val first = NextEpisodePolicy.playOrder(loadOrNull { episodes(provider, season.id) }.orEmpty()).firstOrNull()
            if (first != null) return SeasonEpisode(first, season)
        }
        return null
    }

    /**
     * The Saison [current] belongs to, with its Épisodes, for the list under the portrait player. The
     * cache usually names it: one read then, and no other Saison is asked even if that one fails.
     * Null when unknown, or when the Programme has no Saison.
     */
    suspend fun seasonOf(provider: Provider, showId: ShowId, current: EpisodeId): SeasonEpisodes? {
        val seasons = loadOrNull { seasons(provider, showId) } ?: return null
        val cached = dao.episodesById(listOf(current.value)).firstOrNull()?.seasonId
        seasons.firstOrNull { it.id == cached }?.let { season ->
            return loadOrNull { episodes(provider, season.id) }?.takeIf { it.isNotEmpty() }?.let { SeasonEpisodes(season, it) }
        }
        for (season in seasons) {
            val listed = loadOrNull { episodes(provider, season.id) }.orEmpty()
            if (listed.any { it.id == current }) return SeasonEpisodes(season, listed)
        }
        return null
    }

    /**
     * What the Programme page needs beyond the selected Saison (ROADMAP §M4): the hero target
     * (ProgrammeHeroPolicy) and the Saisons whose Épisodes are all watched. With a viewing
     * history every numbered Saison is read (cache-first; one crawl per Programme), without
     * one only the first numbered Saison, or the first unnumbered one of a magazine. A Chaîne
     * whose calls must stay few (Arte) is not asked again after a Saison that failed: the others
     * come from the cache, whatever their age.
     */
    suspend fun programmeView(
        provider: Provider,
        showId: ShowId,
        seasons: List<Season>,
        channelIds: List<String>,
    ): ProgrammeView {
        val profile = profile()
        val resume = resumeFor(profile, showId, channelIds)
        val history = dao.progressOfShow(profile, showId.value).isNotEmpty()
        val numbered = NextEpisodePolicy.numberedSeasons(seasons)
        val toLoad = when {
            numbered.isEmpty() -> seasons.take(1)
            history -> numbered
            else -> numbered.take(1)
        }
        val episodesBySeason = LinkedHashMap<SeasonId, List<Episode>>()
        var cacheOnly = false
        for (season in toLoad) {
            val listed = if (cacheOnly) {
                dao.episodes(season.id.value).ifEmpty { null }
            } else {
                loadOrNull { loadEpisodes(provider, season.id) { cacheOnly = provider.listingMaxAgeMs > 0 } }
            }
            listed?.let { episodesBySeason[season.id] = it.asListed() }
        }
        val watched = watchedAmong(profile, episodesBySeason.values.flatten())
        var target = ProgrammeHeroPolicy.target(resume, seasons, episodesBySeason, watched)
        if (target is HeroTarget.Resume && target.season == null) {
            // In a Saison not read here: the episodes cache still knows which one.
            val seasonId = dao.episodesById(listOf(target.item.episodeId.value)).firstOrNull()?.seasonId
            target = target.copy(season = seasons.firstOrNull { it.id == seasonId })
        }
        return ProgrammeView(target, ProgrammeHeroPolicy.watchedSeasons(seasons, episodesBySeason, watched))
    }

    private suspend fun watchedAmong(profile: String, episodes: List<Episode>): Set<EpisodeId> =
        episodeProgress(profile, episodes.map { it.id }).filterValues { it.watched }.keys

    private suspend fun <T> loadOrNull(load: suspend () -> T): T? = try {
        load()
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    /**
     * « Marquer comme vu »: a Progression at 100 % (position = duration), so the
     * Épisode leaves Reprendre and reads « ✓ Vu ». An unknown [durationSeconds]
     * falls back to the saved row, then the cached Épisode. With no duration at
     * all, the row stores duration = position (at least
     * ResumePolicy.MIN_POSITION_SECONDS), which [episodeProgress] and
     * ResumePolicy already read as finished: no extra column. A null [context]
     * keeps the Programme context an earlier save recorded.
     */
    suspend fun markWatched(episodeId: EpisodeId, durationSeconds: Int?, context: ProgressContext? = null) {
        val profile = profile()
        val previous = dao.progress(profile, episodeId.value)
        val duration = durationSeconds ?: previous?.durationSeconds ?: cachedDuration(episodeId)
        dao.putProgress(watchedRow(profile, episodeId, duration, previous, context, clock()))
        tick()
    }

    /**
     * [markWatched] for an Épisode watched in Direct by [profileId] at [at], maybe days ago:
     * what happened to its Progression since then wins, « Marquer comme non vu » included.
     */
    suspend fun markWatchedInDirect(profileId: String, episode: Episode, showId: ShowId, showTitle: String, at: Long) {
        if (!isLiveProfile(profileId)) return
        if ((dao.progressChangedAt(profileId, episode.id.value) ?: Long.MIN_VALUE) > at) return
        val previous = dao.progress(profileId, episode.id.value)
        val duration = episode.durationSeconds ?: previous?.durationSeconds
        val context = ProgressContext(showId, showTitle, episode.title, episode.thumbnailUrl)
        dao.putProgress(watchedRow(profileId, episode.id, duration, previous, context, at))
        tick()
    }

    private fun watchedRow(
        profile: String,
        episodeId: EpisodeId,
        durationSeconds: Int?,
        previous: ProgressEntity?,
        context: ProgressContext?,
        at: Long,
    ): ProgressEntity {
        val duration = durationSeconds?.takeIf { it > 0 }
        val position = duration?.toLong()
            ?: maxOf(previous?.positionSeconds ?: 0L, ResumePolicy.MIN_POSITION_SECONDS)
        return ProgressEntity(
            profileId = profile,
            episodeId = episodeId.value,
            positionSeconds = position,
            durationSeconds = duration ?: position.toInt(),
            updatedAt = at,
            showId = context?.showId?.value ?: previous?.showId,
            showTitle = context?.showTitle ?: previous?.showTitle,
            episodeTitle = context?.episodeTitle ?: previous?.episodeTitle,
            thumbnailUrl = context?.thumbnailUrl ?: previous?.thumbnailUrl,
        )
    }

    /** « Marquer comme non vu »: forgets the Progression of this Épisode. */
    suspend fun markUnwatched(episodeId: EpisodeId) {
        dao.deleteProgress(profile(), episodeId.value, clock())
        tick()
    }

    /**
     * « Marquer la Saison comme vue » (issue #114): [markWatched] on the listed [episodes] of [showId],
     * in one write. One already watched keeps its row: its date stays true, and the Sync has less to
     * send.
     */
    suspend fun markSeasonWatched(episodes: List<Episode>, showId: ShowId, showTitle: String) {
        val profile = profile()
        val previous = dao.progressFor(profile, episodes.map { it.id.value }).associateBy { it.episodeId }
        val at = clock()
        val rows = episodes.mapNotNull { episode ->
            val row = previous[episode.id.value]
            if (row != null && row.isWatched) return@mapNotNull null
            val context = ProgressContext(showId, showTitle, episode.title, episode.thumbnailUrl)
            watchedRow(profile, episode.id, episode.durationSeconds ?: row?.durationSeconds, row, context, at)
        }
        if (rows.isEmpty()) return
        dao.putProgress(rows)
        tick()
    }

    /** « Marquer la Saison comme non vue »: [markUnwatched] on [episodes], the ones in progress included, in one write. */
    suspend fun markSeasonUnwatched(episodes: List<Episode>) {
        val profile = profile()
        val saved = dao.progressFor(profile, episodes.map { it.id.value }).map { it.episodeId }
        if (saved.isEmpty()) return
        dao.deleteProgress(profile, saved, clock())
        tick()
    }

    /** When each of [profiles] finished each of [episodeIds], by Épisode id then Profile. */
    suspend fun finishedAt(episodeIds: List<String>, profiles: Set<String>): Map<String, Map<String, Long>> =
        profiles.flatMap { dao.progressFor(it, episodeIds) }.filter { it.isWatched }
            .groupBy { it.episodeId }
            .mapValues { (_, rows) -> rows.associate { it.profileId to it.updatedAt } }

    /** Finished, as ResumePolicy reads it. */
    private val ProgressEntity.isWatched: Boolean
        get() = durationSeconds != null && durationSeconds > 0 && positionSeconds >= durationSeconds * ResumePolicy.FINISHED_RATIO

    private suspend fun cachedDuration(episodeId: EpisodeId): Int? =
        dao.episodesById(listOf(episodeId.value)).firstOrNull()?.durationSeconds

    /**
     * Home Genre rails, cache only: every Genre in glossary order with its
     * Programmes across [channelIds], interleaved Chaîne by Chaîne (the
     * listings carry no broadcast date to sort on) and de-duplicated on the
     * normalized title. Empty Genres are dropped; each rail is capped at
     * [perRail] cards (the TF1 Index alone lists ~2900 Programmes) and says
     * whether the cap cut it ([GenreRail.hasMore]: the « Tout voir » card).
     */
    suspend fun genreRails(
        channelIds: List<String>,
        perRail: Int = GENRE_RAIL_LIMIT,
    ): List<GenreRail> {
        val listings = channelIds.map { channelId -> listing(channelId).map { ChannelShow(it, channelId) } }
        return Genre.values().mapNotNull { genre ->
            val perChannel = listings.map { listing -> listing.filter { genre in it.show.genres } }
            val merged = ArrayList<ChannelShow>()
            val seen = HashSet<String>()
            val longest = perChannel.maxOfOrNull { it.size } ?: 0
            for (index in 0 until longest) {
                for (listing in perChannel) {
                    val candidate = listing.getOrNull(index) ?: continue
                    if (seen.add(Titles.normalize(candidate.show.title))) merged += candidate
                }
            }
            if (merged.isEmpty()) null else GenreRail(genre, merged.take(perRail), hasMore = merged.size > perRail)
        }
    }

    /**
     * The « Tout voir » grid of [genre], cache only (no crawl, ADR 0002): every Programme of
     * the Genre on [channelIds], arranged by [GenreGrid] (recency, then title). France TV
     * shows what its cached listings hold.
     */
    suspend fun genreGrid(genre: Genre, channelIds: List<String>): List<ChannelShow> {
        val all = channelShows(channelIds)
        return GenreGrid.arrange(all, genre, channelIds = null, now = clock())
    }

    /**
     * Search with an empty query and an active filter: every Programme of [genre] (null: every
     * Genre) on [channelIds], cache only, in the « Tout voir » order (GenreGrid: recency, then
     * title), the same title on two Chaînes kept once. [listedOnly] as in [searchShows].
     */
    suspend fun browse(channelIds: List<String>, genre: Genre?, listedOnly: Set<String> = emptySet()): List<ChannelShow> {
        val all = channelShows(channelIds).filter { it.channelId !in listedOnly || it.show.genres.isNotEmpty() }
        return GenreGrid.arrange(all, genre, channelIds = null, now = clock())
    }

    /**
     * One cover image per Genre for the Genres page, cache only (ADR 0002, no new query): the
     * first Programme with an image of each Genre's « Tout voir » grid, arranged exactly as
     * [genreGrid] does, a Programme covering one Genre only ([GenreCovers.pick]). A Genre
     * with no cover is absent.
     */
    suspend fun genreCovers(channelIds: List<String>): Map<Genre, String> {
        val now = clock()
        val key = CoversKey(channelIds.toList(), channelIds.map { dao.listingAt(it) }, GenreGrid.parisDay(now))
        coversMemo?.takeIf { it.first == key }?.let { return it.second }
        val all = channelShows(channelIds)
        val grids = Genre.values().associateWith { GenreGrid.arrange(all, it, channelIds = null, now = now) }
        val covers = GenreCovers.pick(Genre.values().toList(), grids)
        coversMemo = key to covers
        return covers
    }

    /**
     * What the covers depend on: the Chaînes asked for, each listing's date, and the Paris day
     * recency ranks by. A repeat visit of the Genres page (or Back from a grid) then costs one
     * `listingAt` per Chaîne instead of 10 arrangements of the whole Index; every write through
     * this store drops the memo too ([forget]), so a refresh written within the same millisecond
     * still shows. A write behind this store's back with the same `listingAt` would not be seen;
     * none exists (every listing write goes through [CatalogStore]). A run still in flight when
     * [forget] fires may store its result after the reset; its key holds the old `listingAt`,
     * so the next call misses and recomputes.
     */
    private data class CoversKey(val channelIds: List<String>, val listingAts: List<Long?>, val day: Long)

    @Volatile
    private var coversMemo: Pair<CoversKey, Map<Genre, String>>? = null

    /** Every cached Programme of [channelIds] with its Chaîne, in listing order (the memo makes a repeat free). */
    private suspend fun channelShows(channelIds: List<String>): List<ChannelShow> =
        channelIds.flatMap { channelId -> listing(channelId).map { ChannelShow(it, channelId) } }

    /** Favorites with the Chaîne they are listed on, most recently pinned first. */
    suspend fun favoriteChannelShows(channelIds: List<String>): List<ChannelShow> =
        favoriteChannelShows(profile(), channelIds)

    private suspend fun favoriteChannelShows(profile: String, channelIds: List<String>): List<ChannelShow> {
        val ids = dao.favoriteIds(profile)
        if (ids.isEmpty()) return emptyList()
        val byId = listedByIds(ids, channelIds)
        return ids.mapNotNull { byId[it] }
    }

    /**
     * Listed rows of a few Programmes, on the first of [channelIds] that lists each (the
     * order the full listings used to give), with canonical Genres.
     */
    private suspend fun listedByIds(ids: Collection<String>, channelIds: List<String>): Map<String, ChannelShow> {
        if (ids.isEmpty()) return emptyMap()
        val rank = channelIds.withIndex().associate { it.value to it.index }
        // associateBy keeps the last value of a key: sort the preferred Chaîne last.
        return dao.listedShows(ids.toSet())
            .filter { it.channelId in rank }
            .sortedByDescending { rank.getValue(it.channelId) }
            .associateBy({ it.show.id.value }) { ChannelShow(Genres.canonical(it.show), it.channelId) }
    }

    /**
     * Programme page: Progression of each listed Épisode. Positions under
     * ResumePolicy.MIN_POSITION_SECONDS count as not started and are absent.
     */
    suspend fun episodeProgress(ids: List<EpisodeId>): Map<EpisodeId, EpisodeProgress> =
        if (ids.isEmpty()) emptyMap() else episodeProgress(profile(), ids)

    private suspend fun episodeProgress(profile: String, ids: List<EpisodeId>): Map<EpisodeId, EpisodeProgress> {
        if (ids.isEmpty()) return emptyMap()
        return dao.progressFor(profile, ids.map { it.value })
            .filter { it.positionSeconds >= ResumePolicy.MIN_POSITION_SECONDS }
            .associate { row ->
                EpisodeId(row.episodeId) to EpisodeProgress(row.positionSeconds, row.durationSeconds, row.isWatched)
            }
    }

    /**
     * Search captions: the first Chaîne (in [channelIds] order) listing each
     * Programme. Each listing is read once; unlisted Programmes are absent.
     */
    suspend fun channelsOf(showIds: Collection<ShowId>, channelIds: List<String>): Map<ShowId, String> {
        val wanted = showIds.toHashSet()
        val found = LinkedHashMap<ShowId, String>()
        for (channelId in channelIds) {
            if (found.size == wanted.size) break
            for (show in listing(channelId)) {
                if (show.id in wanted) found.putIfAbsent(show.id, channelId)
            }
        }
        return found
    }

    /** The Programme as cached in the listings of [channelIds], with its Chaîne; null when unlisted. */
    suspend fun listedShow(showId: ShowId, channelIds: List<String>): ChannelShow? {
        for (channelId in channelIds) {
            listing(channelId).firstOrNull { it.id == showId }?.let { return ChannelShow(it, channelId) }
        }
        return null
    }

    /**
     * The Reprendre target of this Programme: its newest unfinished Épisode,
     * or null. Unlike the Home rail, a newer finished Épisode does not hide an
     * older unfinished one: on its own page every Progression counts. An
     * expired Épisode (episodes cache) is skipped, as on the Home rail.
     */
    suspend fun resumeFor(showId: ShowId, channelIds: List<String>): ResumeItem? =
        resumeFor(profile(), showId, channelIds)

    private suspend fun resumeFor(profile: String, showId: ShowId, channelIds: List<String>): ResumeItem? {
        // Queried per Programme: a long history of other Programmes never hides it.
        val rows = dao.progressOfShow(profile, showId.value)
        val ends = availabilityEnds(rows.map { it.episodeId })
        val now = now()
        val row = rows.firstOrNull {
            ResumePolicy.resumeAt(Progress(EpisodeId(it.episodeId), it.positionSeconds, it.updatedAt), it.durationSeconds) != null &&
                ends[it.episodeId]?.isBefore(now) != true
        } ?: return null
        val listing = listedShow(showId, channelIds)
        return ResumeItem(
            episodeId = EpisodeId(row.episodeId),
            showId = showId,
            showTitle = row.showTitle ?: listing?.show?.title.orEmpty(),
            episodeTitle = row.episodeTitle.orEmpty(),
            thumbnailUrl = row.thumbnailUrl ?: listing?.show?.backdropUrl,
            backdropUrl = listing?.show?.backdropUrl ?: row.thumbnailUrl,
            channelId = listing?.channelId,
            positionSeconds = row.positionSeconds,
            durationSeconds = row.durationSeconds,
            updatedAtEpochMs = row.updatedAt,
            availableUntil = ends[row.episodeId],
        )
    }

    suspend fun progressFor(episodeId: EpisodeId): Progress? {
        val saved = dao.progress(profile(), episodeId.value) ?: return null
        return Progress(episodeId, saved.positionSeconds, saved.updatedAt)
    }

    /** Resume position for this Épisode, or null to start from zero (SPEC §Player). */
    suspend fun resumeAtFor(episodeId: EpisodeId): Long? {
        val saved = dao.progress(profile(), episodeId.value) ?: return null
        return ResumePolicy.resumeAt(
            Progress(episodeId, saved.positionSeconds, saved.updatedAt),
            saved.durationSeconds,
        )
    }

    /**
     * Favorites rendered on the Home row, most recent first. Only shows
     * still present in the cached listings are returned.
     */
    suspend fun favoriteShows(channelIds: List<String>): List<Show> {
        val ids = dao.favoriteIds(profile())
        if (ids.isEmpty()) return emptyList()
        val wanted = ids.toSet()
        val byId = HashMap<String, Show>()
        for (channelId in channelIds) {
            for (show in listing(channelId)) {
                if (show.id.value in wanted) byId[show.id.value] = show
            }
        }
        return ids.mapNotNull { byId[it] }
    }

    suspend fun isFavorite(showId: ShowId): Boolean = isFavorite(profile(), showId)

    private suspend fun isFavorite(profile: String, showId: ShowId): Boolean =
        dao.favoriteIds(profile).contains(showId.value)

    /** Returns the new state: true when the show is now pinned (read and written for one Profile). */
    suspend fun toggleFavorite(showId: ShowId): Boolean {
        val profile = profile()
        val pinned = !isFavorite(profile, showId)
        if (pinned) dao.putFavorite(profile, showId.value, clock()) else dao.removeFavorite(profile, showId.value, clock())
        tick()
        return pinned
    }

    /**
     * The Profile whose Progress, pins and « À suivre » dismissals a call reads and writes,
     * resolved once per public operation so a switch never splits one.
     */
    private suspend fun profile(): String = currentProfileId()

    private fun filter(shows: List<Show>, genre: Genre?): List<Show> =
        if (genre == null) shows else shows.filter { genre in it.genres }

    companion object {
        const val TTL_MS: Long = 12 * 60 * 60 * 1000

        /** A pin whose page answered with an error is asked again after this. */
        const val FAILED_PIN_MS: Long = 60 * 60 * 1000

        /** Cap of the Home "Reprendre" rail. */
        const val RESUME_LIMIT = 20

        /** Cap of each Home Genre rail. */
        const val GENRE_RAIL_LIMIT = 40

        /** Progress rows scanned to fill the rail (several per Programme). */
        private const val RESUME_SCAN = 200

        /** How long a watched Programme stays listed on a Chaîne that lists recent ones only. */
        private const val HOUSEHOLD_KEEP_MS: Long = 30L * 24 * 60 * 60 * 1000

        /** Pinned Programmes refreshed at once when Home opens. */
        const val PINNED_PARALLELISM = 3

        /** Channels carrying France TV listings (SPEC §Provider France TV). */
        val FTV_CHANNEL_IDS = listOf("france-2", "france-3", "france-4", "france-5", "franceinfo")
    }
}

/** One Home Genre rail; [hasMore] when the cap left Programmes out (« Tout voir » card). */
data class GenreRail(val genre: Genre, val shows: List<ChannelShow>, val hasMore: Boolean)

/** The Programme page hero target and the Saisons to check (all their Épisodes watched). */
data class ProgrammeView(val target: HeroTarget?, val watchedSeasons: Set<SeasonId>)
