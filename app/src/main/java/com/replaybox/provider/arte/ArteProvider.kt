package com.replaybox.provider.arte

import com.replaybox.core.model.Channel
import com.replaybox.core.model.Episode
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Season
import com.replaybox.core.model.SeasonId
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.model.Stream
import com.replaybox.core.model.Titles
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.ProgrammeMemo
import com.replaybox.provider.api.Provider
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Instant

/**
 * Arte (SPEC « Provider Arte »): anonymous, no DRM, no Index. The owner accepted Arte's API on
 * condition that calls stay few, so each path has its bound: [ArteGenres.LISTING] pages per
 * refresh, at most one refresh per [listingMaxAgeMs], [MAX_QUESTIONS] more requests to group the
 * Épisodes by collection (each asked once, [ArteLinksStore]), one page and [MAX_SEARCH_QUESTIONS]
 * requests per search, [MAX_COLLECTION_PAGES] pages per Programme.
 */
class ArteProvider(
    private val http: ArteHttp = ArteHttp(),
    private val store: ArteLinksStore = InMemoryArteLinksStore(),
    private val clock: () -> Long = System::currentTimeMillis,
) : Provider {

    override val channel: Channel = Channel(CHANNEL_ID, "Arte")

    override val listingMaxAgeMs: Long get() = LISTING_MAX_AGE_MS

    override val listsRecentOnly: Boolean get() = true

    override val searchesRemotely: Boolean get() = true

    /** Good pages of a refresh that failed half-way: the next try only asks for the others. */
    private val pages = ProgrammeMemo<String, ArteContent>(clock = clock)
    private val programmes = ProgrammeMemo<ShowId, ArteProgramme>(clock = clock)
    private val searches = ProgrammeMemo<String, List<Show>>(clock = clock)

    private var links: ArteLinks? = null
    private val linksLock = Mutex()

    private suspend fun links(): ArteLinks = linksLock.withLock { links ?: store.load().also { links = it } }

    private suspend fun remember(change: (ArteLinks) -> ArteLinks) = linksLock.withLock {
        val before = links ?: store.load()
        val after = change(before)
        links = after
        if (after != before) store.save(after)
    }

    // ---- Listing ----

    override suspend fun shows(genre: Genre?): List<Show> {
        val listed = coroutineScope {
            ArteGenres.LISTING.flatMap { category -> (1..category.pages).map { page -> async { listing(category, page) } } }.awaitAll()
        }.flatten()
        if (listed.isEmpty()) throw IOException("Listing Arte vide")
        val shows = arrange(listed, MAX_QUESTIONS, readCollections = true)
        remember { it.pruned(clock()) }
        return if (genre == null) shows else shows.filter { genre in it.genres }
    }

    private suspend fun listing(category: ArteCategory, page: Int): List<ArteListed> {
        val key = ArteHttp.listingUrl(category.code, category.subcategory, page)
        val content = pages.get(key) ?: orNullIfMissing { http.listing(category.code, category.subcategory, page) }
            ?.also { pages.put(key, it) }
        return content?.items.orEmpty().map { ArteListed(it, setOf(category.genre)) }
    }

    /**
     * [ArteFamilies.arrange], asking Arte at most [budget] questions, a few at a time: one answer
     * often names the collection of several productions. The first failure ends the questions, never
     * the listing: a family without an answer is shown as it is and asked about next time.
     */
    private suspend fun arrange(listed: List<ArteListed>, budget: Int, readCollections: Boolean): List<Show> {
        var left = budget
        while (true) {
            val arranged = arrange(listed)
            val batch = minOf(left, ArteHttp.MAX_PARALLEL)
            val questions: List<suspend () -> Unit> =
                (arranged.toAsk.map<String, suspend () -> Unit> { id -> { ask(id) } } +
                    arranged.toRead.takeIf { readCollections }.orEmpty().map { id -> { describe(id, http.collection(id)) } })
                    .take(batch)
            if (questions.isEmpty()) return arranged.shows
            left -= questions.size
            val answered = coroutineScope { questions.map { question -> async { succeeds(question) } }.awaitAll() }
            if (false in answered) return arrange(listed).shows
        }
    }

    private suspend fun arrange(listed: List<ArteListed>): ArteArrangement {
        lateinit var arranged: ArteArrangement
        remember { known -> ArteFamilies.arrange(listed, known, clock()).also { arranged = it }.links }
        return arranged
    }

    private suspend fun succeeds(question: suspend () -> Unit): Boolean = try {
        question()
        true
    } catch (_: IOException) {
        false
    }

    /** Which collection the production of [programId] belongs to. */
    private suspend fun ask(programId: String) {
        val page = orNullIfMissing { http.program(programId) }
        answer(programId, page?.let { collectionOf(it, programId) })
    }

    private suspend fun answer(programId: String, parent: ArteParentLink?) = remember { known ->
        val now = clock()
        known.copy(
            parents = known.parents + (programId.substringBefore('-') to ArteLinks.Parent(parent?.id, now, now)),
            collections = if (parent == null || parent.id in known.collections) known.collections else {
                known.collections + (parent.id to ArteLinks.Collection(parent.title, now))
            },
        )
    }

    /**
     * The collection an Épisode is an Épisode of. A Saison gives way to its series, and the themes
     * a programme is also filed under (TOPIC, EVENT, OTHER_COLLECTION) are no Programme. Read
     * on the programme itself, never on the ones its page shows beside it.
     */
    private fun collectionOf(page: ArtePage, programId: String): ArteParentLink? =
        page.zones.flatMap { it.content.items }.filter { it.programId == programId }.flatMap { it.parents }
            .filter { it.catalogType in COLLECTION_TYPES && it.id.startsWith("RC-") }
            .minByOrNull { COLLECTION_TYPES.indexOf(it.catalogType) }

    private suspend fun describe(id: String, page: ArtePage) = remember { known ->
        val now = clock()
        val before = known.collections[id]
        val title = page.title ?: before?.title ?: return@remember known
        known.copy(
            collections = known.collections + (
                id to ArteLinks.Collection(title, now, page.synopsis ?: before?.synopsis, page.imageUrl ?: before?.imageUrl, read = true)
                ),
        )
    }

    // ---- Programme page ----

    override suspend fun seasons(show: ShowId): List<Season> = ArteParsers.seasons(show, programme(show))

    override suspend fun episodes(season: SeasonId?): List<Episode> {
        val show = season?.let(ArteParsers::showOf)
            ?: throw IllegalArgumentException("Arte episodes(season=null) requires a season id carrying the Programme")
        return ArteParsers.episodes(season, programme(show))
    }

    private suspend fun programme(show: ShowId): ArteProgramme {
        programmes.get(show)?.let { return it }
        val id = ArteParsers.arteId(show)
        val loaded = if (id.startsWith("RC-")) collection(id) else family(id)
        programmes.put(show, loaded)
        return loaded
    }

    private suspend fun collection(id: String): ArteProgramme {
        val page = orNullIfMissing { http.collection(id) } ?: return NOTHING_LEFT
        describe(id, page)
        val items = ArrayList<ArteItem>()
        var budget = MAX_COLLECTION_PAGES - 1
        for (zone in ArteParsers.episodeZones(page)) {
            var content: ArteContent? = zone.content
            while (content != null) {
                items += content.items
                content = content.next?.takeIf { budget-- > 0 }?.let { http.next(it) }
            }
        }
        val playable = ArteParsers.playable(items, now())
        remember { known ->
            val at = clock()
            val productions = playable.filter { it.looksLikeEpisode }.map { it.production }.distinct()
                .filter { known.parents[it]?.collectionId == null }
            known.copy(parents = known.parents + productions.associateWith { ArteLinks.Parent(id, at, at) })
        }
        return ArteProgramme.of(page.title.orEmpty(), page.kind, playable)
    }

    /**
     * A lone programme, or a family listed before its collection was known: opening it asks the
     * question and shows the whole collection at once. When the programme naming the family is
     * gone, another member answers for it; when all are, the Programme is empty, not in error.
     */
    private suspend fun family(id: String): ArteProgramme {
        val known = links()
        known.parents[id.substringBefore('-')]?.collectionId?.takeIf { known.groupOf(id) != null }?.let { return collection(it) }
        val gone = HashSet<String>()
        var found: Pair<ArtePage, ArteItem>? = null
        for (member in (listOf(id) + known.groupOf(id)?.members.orEmpty()).distinct().take(1 + MAX_PARTS)) {
            found = orNullIfMissing { http.program(member) }?.let { page -> page.item(member)?.let { page to it } }
            if (found != null) break
            gone += member
        }
        val (page, own) = found ?: return NOTHING_LEFT
        if (!own.looksLikeEpisode || (own.isConcert && own.part == null)) return ArteProgramme.of(own.title, null, listOf(own))
        val parent = collectionOf(page, own.programId)
        answer(own.programId, parent)
        if (parent != null) return collection(parent.id)

        val title = Titles.normalize(own.baseTitle)
        val numbered = own.part != null
        fun isPart(item: ArteItem) = numbered && Titles.normalize(item.baseTitle) == title
        val beside = page.zones.filter { it.code.startsWith("program_playNext_") }.flatMap { it.content.items }.filter(::isPart)
        val missing = known.groupOf(id)?.members.orEmpty()
            .filter { member -> member != own.programId && member !in gone && beside.none { it.programId == member } }
            .takeIf { numbered }.orEmpty().take(MAX_PARTS)
        val fetched = missing.mapNotNull { member ->
            orNullIfMissing { http.program(member) }?.item(member)
        }.filter(::isPart)
        val parts = ArteParsers.playable(listOf(own) + beside + fetched, now()).sortedBy { it.partNumber }
        // Nothing playable: the programme itself, whose Flux says why (« pas encore disponible »).
        return ArteProgramme.of(own.baseTitle.takeIf { parts.size > 1 } ?: own.title, null, parts.ifEmpty { listOf(own) })
    }

    private fun ArtePage.item(programId: String): ArteItem? =
        zones.flatMap { it.content.items }.firstOrNull { it.programId == programId }

    // ---- Search and Flux ----

    override suspend fun search(query: String): List<Show> {
        val wanted = Titles.normalize(query)
        if (wanted.length < MIN_QUERY) return emptyList()
        searches.get(wanted)?.let { return it }
        val listed = http.search(query.trim(), page = 1).items.map { ArteListed(it, ArteGenres.ofSearch(it.genreId)) }
        val shows = arrange(listed, MAX_SEARCH_QUESTIONS, readCollections = false)
        searches.put(wanted, shows)
        return shows
    }

    override suspend fun stream(episode: EpisodeId): Stream {
        val config = orNullIfMissing { http.config(ArteParsers.programId(episode)) }
            ?: throw ContentUnavailableException(ContentUnavailableException.Reason.EXPIRED)
        return http.parsed(config) { ArteParsers.stream(it, now()) }
    }

    private fun now(): Instant = Instant.ofEpochMilli(clock())

    private suspend fun <T : Any> orNullIfMissing(get: suspend () -> T): T? = try {
        get()
    } catch (error: ArteHttpException) {
        if (error.code == 404) null else throw error
    }

    companion object {
        const val CHANNEL_ID = "arte"

        /** The TTL of the cache (ADR 0002): a launch within it asks Arte nothing. */
        const val LISTING_MAX_AGE_MS = 12L * 60 * 60 * 1000

        /** Requests a refresh may add to its listing pages: collections to find, then to describe. */
        const val MAX_QUESTIONS = 30
        const val MAX_SEARCH_QUESTIONS = 3
        const val MIN_QUERY = 3

        /** 20 Épisodes a page: the 200 newest of a magazine. */
        const val MAX_COLLECTION_PAGES = 10
        private const val MAX_PARTS = 5

        /** Arte no longer knows the Programme. */
        private val NOTHING_LEFT = ArteProgramme.of("", null, emptyList())

        /** By preference. */
        private val COLLECTION_TYPES = listOf("SERIES", "MAGAZINE", "MINI_SERIES", "SEASON")
    }
}
