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
import com.replaybox.provider.api.BackgroundWork
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.Listing
import com.replaybox.provider.api.ProgrammeMemo
import com.replaybox.provider.api.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.coroutineContext

/**
 * Arte (SPEC « Provider Arte »): anonymous, no DRM, no Index. The owner accepted Arte's API on
 * condition that calls stay few, so each path has its bound: [ArteGenres.LISTING] pages per
 * refresh, at most one refresh per [listingMaxAgeMs], [MAX_QUESTIONS] more requests to group the
 * Épisodes by collection (each asked once, [ArteLinksStore]), one page per search,
 * [MAX_COLLECTION_PAGES] pages per Programme. On top, [ArteBudget] caps all that runs in the
 * background, whatever fails.
 *
 * Everything runs off the caller's thread: Search and the Programme page call from the main one,
 * and an answer is up to 1 MB of JSON.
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

    private val budget: ArteBudget get() = http.budget

    /** Good pages of a refresh that failed: the next try, an hour later, only asks for the others. */
    private val pages = ProgrammeMemo<String, ArteContent>(lifetimeMs = 2 * ArteBudget.FAILED_MS, clock = clock)
    private val programmes = ProgrammeMemo<ShowId, ArteProgramme>(clock = clock)
    private val searches = ProgrammeMemo<String, List<Show>>(clock = clock)

    /** The items of the last [listing], for [refineListing]. */
    @Volatile
    private var toRefine: Listed? = null

    private class Listed(val items: List<ArteListed>, val complete: Boolean)

    private var links: ArteLinks? = null
    private var saved: ArteLinks? = null
    private val linksLock = Mutex()

    private suspend fun links(): ArteLinks = linksLock.withLock { loaded() }

    private fun loaded(): ArteLinks = links ?: store.load().also {
        links = it
        saved = it
    }

    /** In memory only: [save] writes the file, once per listing, page or search. */
    private suspend fun remember(change: (ArteLinks) -> ArteLinks) = linksLock.withLock { links = change(loaded()) }

    private suspend fun save() = linksLock.withLock {
        val current = loaded().pruned(clock())
        links = current
        if (current != saved) store.save(current)
        saved = current
    }

    private suspend fun <T> offMain(work: suspend CoroutineScope.() -> T): T = withContext(Dispatchers.IO, work)

    // ---- Listing ----

    override suspend fun shows(genre: Genre?): List<Show> {
        val shows = listing().shows
        return if (genre == null) shows else shows.filter { genre in it.genres }
    }

    /** Always [BackgroundWork]: the stored listing is on screen meanwhile. */
    override suspend fun listing(): Listing = withContext(Dispatchers.IO + BackgroundWork + ListingPass) {
        budget.checkListing()
        val listed = try {
            read()
        } catch (error: ArteUnreachableException) {
            // The box has no network: Arte did not fail, « Réessayer » may ask at once.
            throw error
        } catch (error: IOException) {
            budget.listingTried(ok = false)
            throw error
        }
        val shows = arrange(listed.items).shows
        save()
        budget.listingTried(ok = true)
        toRefine = listed
        Listing(shows, listed.complete)
    }

    /**
     * Every page, or all but [MAX_MISSING_PAGES]: one bad page must not cost the whole evening's
     * listing. Past that, or without a network, the pages not asked yet are left alone.
     */
    private suspend fun read(): Listed {
        val failures = java.util.Collections.synchronizedList(ArrayList<IOException>())
        fun noNetwork() = synchronized(failures) { failures.firstOrNull { it is ArteUnreachableException } }
        val gate = Semaphore(ArteHttp.MAX_PARALLEL)
        val listed = coroutineScope {
            ArteGenres.LISTING.flatMap { category -> (1..category.pages).map { category to it } }.map { (category, page) ->
                async {
                    gate.withPermit {
                        if (failures.size > MAX_MISSING_PAGES || noNetwork() != null) return@withPermit emptyList()
                        try {
                            listing(category, page)
                        } catch (error: IOException) {
                            failures += error
                            emptyList()
                        }
                    }
                }
            }.awaitAll()
        }.flatten()
        noNetwork()?.let { throw it }
        if (failures.size > MAX_MISSING_PAGES) throw failures.first()
        if (listed.isEmpty()) throw failures.firstOrNull() ?: IOException("Listing Arte vide")
        return Listed(listed, complete = failures.isEmpty())
    }

    private suspend fun listing(category: ArteCategory, page: Int): List<ArteListed> {
        val key = ArteHttp.listingUrl(category.code, category.subcategory, page)
        val content = pages.get(key) ?: orNullIfMissing { http.listing(category.code, category.subcategory, page) }
            ?.also { pages.put(key, it) }
        return content?.items.orEmpty().map { ArteListed(it, setOf(category.genre)) }
    }

    /**
     * Asks Arte at most [MAX_QUESTIONS] questions, a few at a time: one answer often names the
     * collection of several productions. A question that fails is left for the next refresh; a
     * refusal or a lost network ends them all. A family without an answer stays as it was listed.
     */
    override suspend fun refineListing(): Listing? = withContext(Dispatchers.IO + BackgroundWork + ListingPass) {
        val listed = toRefine ?: return@withContext null
        toRefine = null
        var left = MAX_QUESTIONS
        val asked = HashSet<String>()
        while (left > 0) {
            val arranged = arrange(listed.items)
            // Programmes to ask about first, then collections (RC-…) to describe.
            val questions = (arranged.toAsk + arranged.toRead).filter { it !in asked }.take(minOf(left, ArteHttp.MAX_PARALLEL))
            if (questions.isEmpty()) break
            left -= questions.size
            asked += questions
            val goOn = coroutineScope { questions.map { id -> async { mayGoOn(id) } }.awaitAll() }
            if (false in goOn) break
        }
        if (asked.isEmpty()) return@withContext null
        val shows = arrange(listed.items).shows
        save()
        Listing(shows, listed.complete)
    }

    private suspend fun arrange(listed: List<ArteListed>): ArteArrangement {
        lateinit var arranged: ArteArrangement
        remember { known -> ArteFamilies.arrange(listed, known, clock()).also { arranged = it }.links }
        return arranged
    }

    private suspend fun mayGoOn(id: String): Boolean = try {
        if (id.startsWith("RC-")) describe(id, orNullIfMissing { http.collection(id) }) else ask(id)
        true
    } catch (error: ArteHttpException) {
        !error.isRefusal
    } catch (_: ArteUnreadableException) {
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

    /** A null [page]: Arte has none, so there is nothing more to read. */
    private suspend fun describe(id: String, page: ArtePage?) = remember { known ->
        val now = clock()
        val before = known.collections[id]
        val title = page?.title ?: before?.title ?: return@remember known
        known.copy(
            collections = known.collections + (
                id to ArteLinks.Collection(title, now, page?.synopsis ?: before?.synopsis, page?.imageUrl ?: before?.imageUrl, read = true)
                ),
        )
    }

    // ---- Programme page ----

    override suspend fun seasons(show: ShowId): List<Season> = offMain { ArteParsers.seasons(show, programme(show)) }

    override suspend fun episodes(season: SeasonId?): List<Episode> = offMain {
        val show = season?.let(ArteParsers::showOf)
            ?: throw IllegalArgumentException("Arte episodes(season=null) requires a season id carrying the Programme")
        ArteParsers.episodes(season, programme(show))
    }

    override suspend fun show(id: ShowId): Show? = offMain {
        val programme = programme(id)
        val arteId = ArteParsers.arteId(currentId(id))
        ArteFamilies.fromPage(arteId, links().collections[arteId], programme)
    }

    /** Whether a programme on air has a page, and until when that answer holds. */
    private class PageAnswer(val exists: Boolean, val until: Long)

    private val pagesAsked = java.util.concurrent.ConcurrentHashMap<String, PageAnswer>()

    /** The programme's own page says, once, which collection it belongs to; a part goes by its group. */
    override suspend fun unlistedId(show: ShowId): ShowId? = withContext(Dispatchers.IO + BackgroundWork) {
        val id = ArteParsers.arteId(show)
        val known = links()
        val answer = known.parents[id.substringBefore('-')]?.takeIf { clock() - it.askedAt < ArteLinks.ASK_AGAIN_MS }
        // « No collection » is said of a whole production: it does not prove that this part has a page.
        if (answer?.collectionId == null && known.groupOf(id) == null && !hasPage(id)) return@withContext null
        val current = currentId(show)
        if (current != show) current else links().groupOf(id)?.let { ArteParsers.showId(it.lead) } ?: show
    }

    private suspend fun hasPage(id: String): Boolean {
        pagesAsked[id]?.takeIf { clock() < it.until }?.let { return it.exists }
        val page = try {
            orNullIfMissing { http.program(id) }
        } catch (error: ArteUnreachableException) {
            throw error
        } catch (error: IOException) {
            pagesAsked[id] = PageAnswer(false, clock() + ArteBudget.FAILED_MS)
            throw error
        }
        if (page != null) {
            answer(id, collectionOf(page, id))
            save()
        }
        pagesAsked[id] = PageAnswer(page != null, clock() + LISTING_MAX_AGE_MS)
        return page != null
    }

    /** The collection of a family listed, pinned or synced before Arte named it. */
    override suspend fun currentId(show: ShowId): ShowId {
        val id = ArteParsers.arteId(show)
        if (!show.value.startsWith(ArteParsers.ID_PREFIX) || id.startsWith("RC-")) return show
        return offMain {
            val known = links()
            val collection = known.parents[id.substringBefore('-')]?.collectionId?.takeIf { it in known.collections }
            // A lone film (…-000-A) shares its production number with nothing.
            val family = id.split('-').getOrNull(1) != "000" || known.groupOf(id) != null
            if (collection != null && family) ArteParsers.showId(collection) else show
        }
    }

    override suspend fun knownTitle(show: ShowId): String? = offMain { links().collections[ArteParsers.arteId(show)]?.title }

    private suspend fun programme(show: ShowId): ArteProgramme {
        val current = currentId(show)
        programmes.get(current)?.let { return it }
        val background = BackgroundWork.isIn(coroutineContext)
        if (background) budget.checkProgramme(current.value)
        val id = ArteParsers.arteId(current)
        val loaded = try {
            if (id.startsWith("RC-")) collection(id) else family(id)
        } catch (error: IOException) {
            if (background && error !is ArteUnreachableException) budget.programmeTried(current.value, ok = false)
            throw error
        }
        save()
        // Under the collection's id too when the page just named it: its Saisons cost nothing more.
        for (key in setOf(current, currentId(show))) {
            programmes.put(key, loaded)
            if (background) budget.programmeTried(key.value, ok = true)
        }
        return loaded
    }

    private suspend fun collection(id: String): ArteProgramme {
        val page = orNullIfMissing { http.collection(id) } ?: return NOTHING_LEFT
        describe(id, page)
        val items = ArrayList<ArteItem>()
        var left = MAX_COLLECTION_PAGES - 1
        for (zone in ArteParsers.episodeZones(page)) {
            var content: ArteContent? = zone.content
            while (content != null) {
                items += content.items
                content = content.next?.takeIf { left-- > 0 }?.let { http.next(it) }
            }
        }
        val playable = ArteParsers.playable(items, now())
        remember { known ->
            val at = clock()
            // Only a series or a magazine is where its Épisodes come from, not a theme or a festival,
            // and a programme's own page, read lately, knows better.
            val productions = if (page.kind !in ArteParsers.KEPT_KINDS) emptyList() else {
                playable.filter { it.looksLikeEpisode && !it.isConcert }.map { it.production }.distinct().filter {
                    val told = known.parents[it]
                    told == null || (told.collectionId == null && at - told.askedAt >= ArteLinks.ASK_AGAIN_MS)
                }
            }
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

    /** One request, no question: a family found here is resolved when its page opens. */
    override suspend fun search(query: String): List<Show> {
        val wanted = Titles.normalize(query)
        if (wanted.length < MIN_QUERY) return emptyList()
        searches.get(wanted)?.let { return it }
        return offMain {
            val listed = http.search(query.trim(), page = 1).items.map { ArteListed(it, ArteGenres.ofSearch(it.genreId)) }
            val shows = arrange(listed).shows
            save()
            searches.put(wanted, shows)
            shows
        }
    }

    override suspend fun stream(episode: EpisodeId): Stream = offMain {
        val config = orNullIfMissing { http.config(ArteParsers.programId(episode)) }
            ?: throw ContentUnavailableException(ContentUnavailableException.Reason.EXPIRED)
        http.parsed(config) { ArteParsers.stream(it, now()) }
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

        /** Pages a refresh may miss and still be stored. */
        const val MAX_MISSING_PAGES = 5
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
