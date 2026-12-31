package com.replaybox.provider.arte

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.api.BackgroundWork
import com.replaybox.provider.api.RefreshPausedException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class ArteProviderTest {
    private val arte = FakeArte()
    private val store = InMemoryArteLinksStore()
    private var now = ARTE_NOW.toEpochMilli()

    private val ledger = InMemoryArteLedgerStore()

    /** A new process each time: only the stores survive. */
    private fun provider(store: ArteLinksStore = this.store) =
        ArteProvider(ArteHttp(arte, retryDelayMs = 0, budget = ArteBudget(ledger) { now }), store) { now }

    /** A whole pass, as CatalogStore runs it. */
    private fun pass(provider: ArteProvider = provider()): List<Show> = blocking {
        val listed = provider.listing()
        (provider.refineListing() ?: listed).shows
    }

    /** Page 1 of one category holds [items]; every other listing page is empty. */
    private fun listing(category: String, vararg items: String) {
        arte.on("category=$category&page=1", arteZone(*items))
        arte.on("/zones/${ArteHttp.LISTING_ZONE}/", EMPTY_ZONE)
    }

    private fun List<Show>.titles() = map { it.title }
    private fun List<Show>.ids() = map { it.id.value }

    // ---- Listing ----

    @Test
    fun `a refresh reads thirty listing pages, four at a time`() {
        arte.on("/zones/${ArteHttp.LISTING_ZONE}/", arteZone(arteItem("1-000-A", "Un film")))
        arte.delayMs = 1

        val shows = pass()

        assertThat(arte.urls).hasSize(30)
        assertThat(arte.mostParallel).isAtMost(4)
        assertThat(shows.ids()).containsExactly("arte:1-000-A")
    }

    @Test
    fun `the real Séries page shows each collection once and its Épisodes nowhere else`() {
        arte.on("category=SER&page=1", arteFixture("arte_zone_series_page1.json"))
        arte.on("/zones/${ArteHttp.LISTING_ZONE}/", EMPTY_ZONE)
        arte.on("/programs/133087-", arteFixture("arte_program_two_parts.json"))

        val shows = pass()

        assertThat(shows.titles().count { it.startsWith("Les hautes herbes") }).isEqualTo(1)
        assertThat(shows.ids()).contains("arte:RC-021790")
        // Two parts without a collection: one Programme.
        assertThat(shows.filter { it.title.startsWith("La tempête") }.ids()).containsExactly("arte:133087-001-A")
        assertThat(shows.titles()).containsNoDuplicates()
        assertThat(shows.flatMap { it.genres }.toSet()).containsExactly(Genre.SERIES)
        // Only « La tempête se lève » raised a question.
        assertThat(arte.count("/programs/")).isEqualTo(1)
        val film = shows.first { it.id.value == "arte:090544-000-A" }
        assertThat(film.posterUrl).endsWith("/500x750?type=TEXT")
        assertThat(film.backdropUrl).endsWith("/1280x720")
        assertThat(film.recencyAt).isEqualTo(java.time.Instant.parse("2026-12-21T04:00:00Z").toEpochMilli())
    }

    @Test
    fun `concerts stay apart, without any question`() {
        arte.on("category=ARS&page=1", arteFixture("arte_zone_concert_page1.json"))
        arte.on("/zones/${ArteHttp.LISTING_ZONE}/", EMPTY_ZONE)

        val shows = pass()

        assertThat(shows).hasSize(20)
        assertThat(shows.map { it.genres }.distinct()).containsExactly(setOf(Genre.CONCERTS_AND_SHOWS))
        assertThat(arte.urls).hasSize(30)
    }

    @Test
    fun `announced programmes, trailers and themes are left out`() {
        listing(
            "CIN",
            arteItem("1-000-A", "Annoncé", playable = false),
            arteItem("2-000-A", "Bande-annonce", kind = "TRAILER"),
            arteItem("RC-3", "Thème", kind = "TOPIC"),
            arteItem("4-000-A", "Plus tard", start = "2026-12-25T04:00:00Z"),
            arteItem("5-000-A", "Un film"),
        )

        assertThat(pass().titles()).containsExactly("Un film")
    }

    @Test
    fun `Jeunesse is exclusive`() {
        val item = arteItem("1-000-A", "ARTE Journal Junior")
        arte.on("category=ACT", arteZone(item)).on("/zones/${ArteHttp.LISTING_ZONE}/", EMPTY_ZONE)

        val show = pass().single()

        assertThat(com.replaybox.core.model.Genres.canonical(show).genres).containsExactly(Genre.YOUTH)
    }

    @Test
    fun `an Épisode's collection is found, described, and never asked again`() {
        listing("CIN", arteItem("092096-035-A", "Les Beach Boys au cinéma", "Blow up"), arteItem("130432-081-A", "Génération Chalamet", "Blow up"))
        arte.on("/programs/092096-", arteFixture("arte_program_magazine_episode.json"))
        arte.on("/programs/130432-", arteFixture("arte_program_magazine_episode.json"))
        arte.on("/collections/RC-014095/", arteFixture("arte_collection_magazine.json"))

        val show = pass().single()

        assertThat(show.id).isEqualTo(ShowId("arte:RC-014095"))
        assertThat(show.title).isEqualTo("Blow up")
        assertThat(show.synopsis).contains("Luc Lagier")
        assertThat(show.posterUrl).contains("ReHWnVfTCCEsDTAS8QTgSN/500x750?type=TEXT")
        arte.urls.clear()

        // A new process, twelve hours later: the listing only.
        now += 12 * 3_600_000L
        assertThat(pass().ids()).containsExactly("arte:RC-014095")
        assertThat(arte.urls).hasSize(30)
    }

    @Test
    fun `one answer serves every production the collection's name appears on`() {
        val items = (1..12).map { arteItem("$it-001-A", "Sujet $it", "Tracks") }
        listing("DEC", *items.toTypedArray())
        (1..12).forEach { arte.on("/programs/$it-001-A/", arteProgramPage(arteItem("$it-001-A", "Sujet $it", "Tracks", parents = arteParent("RC-9", "Tracks")))) }
        arte.on("/collections/RC-9/", arteCollectionPage("RC-9", "Tracks", "MAGAZINE"))

        assertThat(pass().ids()).containsExactly("arte:RC-9")
        assertThat(arte.count("/programs/")).isAtMost(4)
    }

    @Test
    fun `questions are bounded, and the families left are shown all the same`() {
        val items = (1..80).flatMap { listOf(arteItem("$it-002-A", "Sujet $it b"), arteItem("$it-001-A", "Sujet $it a")) }
        listing("HIS", *items.toTypedArray())
        (1..80).forEach { arte.on("/programs/$it-002-A/", arteProgramPage(arteItem("$it-002-A", "Sujet $it b", parents = arteParent("RC-$it", "Série $it")))) }
        (1..80).forEach { arte.on("/collections/RC-$it/", arteCollectionPage("RC-$it", "Série $it", "TV_SERIES")) }

        val shows = pass()

        assertThat(arte.urls.size).isEqualTo(30 + ArteProvider.MAX_QUESTIONS)
        // One Programme per family, known or not: none hidden, none split.
        assertThat(shows).hasSize(80)
        assertThat(shows.titles()).contains("Série 1")
        assertThat(shows.titles()).contains("Sujet 80 b")

        arte.urls.clear()
        repeat(6) {
            now += 12 * 3_600_000L
            pass()
        }
        assertThat(pass().titles()).containsExactlyElementsIn((1..80).map { "Série $it" })
        assertThat(arte.count("/programs/")).isAtMost(80)
    }

    @Test
    fun `a failing question never fails the listing and ends the questions`() {
        listing("HIS", *(1..40).map { arteItem("$it-001-A", "Sujet $it") }.toTypedArray())
        arte.fail("/programs/", ArteHttpException(429))

        assertThat(pass()).hasSize(40)
        // Those already on their way: the refusal holds back the rest.
        assertThat(arte.count("/programs/")).isAtMost(ArteHttp.MAX_PARALLEL)
    }

    @Test
    fun `a family keeps its id when newer Épisodes arrive`() {
        arte.fail("/programs/")
        listing("HIS", arteItem("7-002-A", "Deux", "Le magazine"), arteItem("7-001-A", "Un", "Le magazine"))
        val before = pass().single()
        now += 12 * 3_600_000L
        listing("HIS", arteItem("7-003-A", "Trois", "Le magazine"), arteItem("7-002-A", "Deux", "Le magazine"))

        val after = pass().single()

        assertThat(before.title).isEqualTo("Le magazine")
        // The member's poster says « Deux »: the app draws the title itself.
        assertThat(before.posterUrl).isNull()
        assertThat(after.id).isEqualTo(before.id)
    }

    @Test
    fun `a few missing pages do not cost the listing, which then says it is incomplete`() {
        arte.on("/zones/${ArteHttp.LISTING_ZONE}/", arteZone(arteItem("1-000-A", "Un film")))
        arte.fail("category=CPO&page=2")

        val listing = blocking { provider().listing() }

        assertThat(listing.shows.titles()).containsExactly("Un film")
        assertThat(listing.complete).isFalse()
        // The failed page was tried twice, nothing else.
        assertThat(arte.urls).hasSize(31)
    }

    @Test
    fun `too many failed pages end the refresh early, and the next one asks only for what is missing`() {
        arte.on("/zones/${ArteHttp.LISTING_ZONE}/", arteZone(arteItem("1-000-A", "Un film")))
        listOf("SCI", "CPO", "ACT").forEach { arte.fail("category=$it") }
        val provider = provider()
        assertThrows(IOException::class.java) { blocking { provider.listing() } }
        val good = arte.urls.filter { url -> arte.failing.keys.none { it in url } }.toSet()
        arte.failing.clear()
        arte.urls.clear()

        // Not before an hour: no request at all.
        now += 59 * 60_000L
        assertThrows(RefreshPausedException::class.java) { blocking { provider.listing() } }
        assertThat(arte.urls).isEmpty()

        now += 60_000L
        assertThat(blocking { provider.listing() }.complete).isTrue()
        assertThat(arte.urls).hasSize(30 - good.size)
        assertThat(arte.urls.toSet().intersect(good)).isEmpty()
    }

    @Test
    fun `after a refusal Arte is left alone twelve hours, a new process included, except by the viewer`() {
        arte.fail("/zones/${ArteHttp.LISTING_ZONE}/", ArteHttpException(429))
        assertThrows(IOException::class.java) { blocking { provider().listing() } }
        // Those already on their way, never retried.
        assertThat(arte.urls.size).isAtMost(ArteHttp.MAX_PARALLEL)
        arte.failing.clear()
        arte.urls.clear()
        arte.on("/zones/", arteZone(arteItem("1-000-A", "Un film")))

        now += 12 * 3_600_000L - 1
        assertThrows(RefreshPausedException::class.java) { blocking { provider().listing() } }
        assertThrows(RefreshPausedException::class.java) {
            blocking { withContext(BackgroundWork) { provider().seasons(ShowId("arte:RC-1")) } }
        }
        assertThat(arte.urls).isEmpty()
        assertThat(blocking { provider().search("film") }).hasSize(1)

        now += 1
        assertThat(blocking { provider().listing() }.shows).hasSize(1)
    }

    @Test
    fun `whatever fails, 150 background requests in twelve hours at most, new processes included`() {
        arte.fail("https://")
        val pins = (1..40).map { ShowId("arte:RC-$it") }
        val sent = ArrayList<Long>()
        // Home opened every five minutes for two days, in a new process each time.
        repeat(2 * 24 * 12) {
            val provider = provider()
            val before = arte.urls.size
            runCatching { blocking { provider.listing() } }
            runCatching { blocking { provider.refineListing() } }
            for (pin in pins) runCatching { blocking { withContext(BackgroundWork) { provider.seasons(pin) } } }
            repeat(arte.urls.size - before) { sent += now }
            now += 5 * 60_000L
        }
        val busiest = sent.maxOf { start -> sent.count { it - start in 0 until 12 * 3_600_000L } }
        assertThat(busiest).isAtMost(ArteBudget.MAX_REQUESTS)
        assertThat(busiest).isGreaterThan(ArteBudget.MAX_REQUESTS / 2)

        // The viewer still gets through.
        val before = arte.urls.size
        assertThrows(IOException::class.java) { blocking { provider().seasons(pins.first()) } }
        assertThat(arte.urls.size).isEqualTo(before + 2)
    }

    @Test
    fun `a pinned Programme that is gone is asked about once in twelve hours`() {
        val pin = ShowId("arte:RC-404")
        fun visit() = runCatching { blocking { withContext(BackgroundWork) { provider().seasons(pin) } } }
        repeat(5) { visit() }
        assertThat(arte.urls).hasSize(1)
        now += 12 * 3_600_000L
        visit()
        assertThat(arte.urls).hasSize(2)
    }

    @Test
    fun `one program page in error does not end the questions`() {
        listing("HIS", *(1..12).map { arteItem("$it-001-A", "Sujet $it") }.toTypedArray())
        (1..12).forEach { arte.on("/programs/$it-001-A/", arteProgramPage(arteItem("$it-001-A", "Sujet $it"))) }
        arte.fail("/programs/1-001-A/")

        pass()

        assertThat(store.load().parents).hasSize(11)
    }

    @Test
    fun `a lost network ends the questions`() {
        listing("HIS", *(1..12).map { arteItem("$it-001-A", "Sujet $it") }.toTypedArray())
        arte.fail("/programs/", IOException("offline"))

        assertThat(pass()).hasSize(12)
        assertThat(arte.count("/programs/")).isEqualTo(2 * ArteHttp.MAX_PARALLEL)
    }

    @Test
    fun `the links file is written once per listing and once for its questions`() {
        val items = (1..12).map { arteItem("$it-001-A", "Sujet $it") }
        listing("HIS", *items.toTypedArray())
        (1..12).forEach { arte.on("/programs/$it-001-A/", arteProgramPage(arteItem("$it-001-A", "Sujet $it"))) }
        var writes = 0
        val counting = object : ArteLinksStore by store {
            override fun save(links: ArteLinks) {
                writes += 1
                store.save(links)
            }
        }

        pass(provider(counting))

        assertThat(writes).isEqualTo(2)
    }

    @Test
    fun `a collection is asked about again after two weeks, once the unknown ones are`() {
        listing("HIS", arteItem("7-001-A", "Un", "Le magazine"))
        fun parent(id: String, title: String) =
            arte.on("/programs/7-001-A/", arteProgramPage(arteItem("7-001-A", "Un", parents = arteParent(id, title))))
        parent("RC-1", "Le magazine")
        assertThat(pass().ids()).containsExactly("arte:RC-1")
        parent("RC-2", "Le nouveau magazine")
        now += 13 * 24 * 3_600_000L
        assertThat(pass().ids()).containsExactly("arte:RC-1")
        now += 24 * 3_600_000L
        assertThat(pass().ids()).containsExactly("arte:RC-2")
    }

    @Test
    fun `Arte's answers are read off the caller's thread`() {
        val main = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "caller") }.asCoroutineDispatcher()
        val threads = java.util.Collections.synchronizedSet(HashSet<String>())
        val spying = object : ArteLinksStore by store {
            override fun save(links: ArteLinks) {
                threads += Thread.currentThread().name
                store.save(links)
            }
        }
        arte.on("/zones/", arteZone(arteItem("7-001-A", "Un film à part")))
        arte.on("/programs/7-001-A/", arteProgramPage(arteItem("7-001-A", "Un film à part", parents = arteParent("RC-7", "La série"))))
        arte.on("/collections/RC-7/", arteCollectionPage("RC-7", "La série", "TV_SERIES", arteItem("7-001-A", "Un")))
        main.use {
            kotlinx.coroutines.runBlocking(main) {
                val provider = provider(spying)
                provider.search("film")
                provider.seasons(ShowId("arte:7-001-A"))
            }
        }
        assertThat(threads).isNotEmpty()
        assertThat(threads.filter { it.startsWith("caller") }).isEmpty()
    }

    @Test
    fun `an empty answer everywhere is a failure, never an empty listing`() {
        assertThrows(IOException::class.java) { pass() }
    }

    // ---- Programme page ----

    @Test
    fun `a magazine page follows its zone, ten pages at most`() {
        val next = "https://api.arte.tv/api/emac/v4/fr/web/zones/z/content?collectionId=RC-9&page=2"
        val page = arteCollectionPage("RC-9", "Tracks", "MAGAZINE", arteItem("1-001-A", "Sujet"))
            .replace("""parentCollections":[]}]""", """parentCollections":[]}],"pagination":{"links":{"next":"$next"}}""")
        arte.on("/collections/RC-9/", page)
        arte.on("zones/z/", """{"data":[${arteItem("1-002-A", "Autre")}],"pagination":{"links":{"next":"$next"}}}""")
        val provider = provider()

        val seasons = blocking { provider.seasons(ShowId("arte:RC-9")) }
        val episodes = blocking { provider.episodes(seasons.single().id) }

        assertThat(episodes.map { it.title }).containsExactly("Sujet", "Autre").inOrder()
        // Saisons and Épisodes share one crawl.
        assertThat(arte.urls).hasSize(ArteProvider.MAX_COLLECTION_PAGES)
    }

    @Test
    fun `opening a family shows its whole collection, whose id it takes`() {
        arte.on("/programs/098037-001-A/", arteFixture("arte_program_mini_series_episode.json"))
        arte.on("/collections/RC-021790/", arteFixture("arte_collection_mini_series.json"))
        val provider = provider()

        val seasons = blocking { provider.seasons(ShowId("arte:098037-001-A")) }

        assertThat(blocking { provider.currentId(ShowId("arte:098037-001-A")) }).isEqualTo(ShowId("arte:RC-021790"))
        assertThat(blocking { provider.episodes(seasons.single().id) }).hasSize(3)
        // The series, not its Saison RC-021791.
        assertThat(store.load().parents["098037"]?.collectionId).isEqualTo("RC-021790")
    }

    @Test
    fun `two parts without a collection follow each other`() {
        arte.on("/programs/133087-001-A/", arteFixture("arte_program_two_parts.json"))
        val provider = provider()

        val season = blocking { provider.seasons(ShowId("arte:133087-001-A")) }.single()
        val episodes = blocking { provider.episodes(season.id) }

        assertThat(season.number).isEqualTo(1)
        assertThat(episodes.map { it.id.value }).containsExactly("arte:133087-001-A", "arte:133087-002-A").inOrder()
        assertThat(arte.urls).hasSize(1)
    }

    @Test
    fun `a concert filed under themes opens alone`() {
        arte.on("/programs/130489-028-A/", arteFixture("arte_program_topics_only.json"))
        val provider = provider()

        val season = blocking { provider.seasons(ShowId("arte:130489-028-A")) }.single()

        assertThat(season.number).isNull()
        assertThat(blocking { provider.episodes(season.id) }.map { it.title }).containsExactly("La Fève")
    }

    // ---- Search ----

    @Test
    fun `under three characters nothing is asked`() {
        assertThat(blocking { provider().search(" ét ") }).isEmpty()
        assertThat(arte.urls).isEmpty()
    }

    @Test
    fun `a search costs one page, and repeats cost nothing`() {
        arte.on("/zones/${ArteHttp.SEARCH_ZONE}/", arteZone(*(1..9).map { arteItem("$it-001-A", "Guerre $it", genreId = 2) }.toTypedArray()))
        (1..9).forEach { arte.on("/programs/$it-001-A/", arteProgramPage(arteItem("$it-001-A", "Guerre $it"))) }
        val provider = provider()

        val shows = blocking { provider.search("Guerre") }
        blocking { provider.search("guerre ") }

        assertThat(shows).hasSize(9)
        assertThat(shows.first().genres).containsExactly(Genre.MOVIES)
        assertThat(arte.urls).hasSize(1)
    }

    @Test
    fun `the real search page keeps programmes and collections, one per family`() {
        arte.on("/zones/${ArteHttp.SEARCH_ZONE}/", arteFixture("arte_search_page2.json"))

        val shows = blocking { provider().search("guerre") }

        assertThat(shows.titles()).doesNotContain("La guerre des espions")
        assertThat(shows.titles().count { it.startsWith("Kiev, un opéra en guerre") }).isEqualTo(1)
        assertThat(shows.ids()).contains("arte:RC-026402")
    }

    // ---- Flux ----

    @Test
    fun `the Flux of an Épisode`() {
        arte.on("/config/fr/132581-000-A", arteFixture("arte_config_film.json"))
        val stream = blocking { provider().stream(EpisodeId("arte:132581-000-A")) }
        assertThat(stream.manifestUrl).contains("132581-000-A")
    }

    @Test
    fun `a programme Arte no longer knows is expired`() {
        val error = assertThrows(ContentUnavailableException::class.java) {
            blocking { provider().stream(EpisodeId("arte:1-000-A")) }
        }
        assertThat(error.reason).isEqualTo(ContentUnavailableException.Reason.EXPIRED)
    }

    // ---- Without a network ----

    @Test
    fun `without a network the pass stops at once, and Réessayer works as soon as it is back`() {
        arte.on("/zones/${ArteHttp.LISTING_ZONE}/", arteZone(arteItem("1-000-A", "Un film")))
        arte.fail("https://", ArteUnreachableException())
        val provider = provider()
        assertThrows(ArteUnreachableException::class.java) { blocking { provider.listing() } }
        // Those already on their way, never retried.
        assertThat(arte.urls.size).isAtMost(ArteHttp.MAX_PARALLEL)
        arte.failing.clear()
        assertThat(blocking { provider.listing() }.shows).hasSize(1)
    }

    @Test
    fun `fifty launches without a network leave the ledger empty`() {
        arte.fail("https://", ArteUnreachableException())
        repeat(50) {
            val provider = provider()
            runCatching { blocking { provider.listing() } }
            for (pin in 1..5) runCatching { blocking { withContext(BackgroundWork) { provider.seasons(ShowId("arte:RC-$pin")) } } }
            now += 60_000L
        }
        assertThat(ledger.load()).isEqualTo(ArteLedger())
        // And the pins are read as soon as it is back.
        arte.failing.clear()
        arte.on("/collections/RC-1/", arteCollectionPage("RC-1", "Tracks", "MAGAZINE", arteItem("1-001-A", "Sujet")))
        assertThat(blocking { withContext(BackgroundWork) { provider().seasons(ShowId("arte:RC-1")) } }).hasSize(1)
    }

    @Test
    fun `a network lost on the way is no incomplete listing, and the good pages are kept`() {
        arte.on("/zones/${ArteHttp.LISTING_ZONE}/", arteZone(arteItem("1-000-A", "Un film")))
        arte.fail("category=ACT", ArteUnreachableException())
        val provider = provider()
        assertThrows(ArteUnreachableException::class.java) { blocking { provider.listing() } }
        val good = arte.urls.filterNot { "category=ACT" in it }
        arte.failing.clear()
        arte.urls.clear()
        assertThat(blocking { provider.listing() }.complete).isTrue()
        assertThat(arte.urls).hasSize(30 - good.size)
    }

    @Test
    fun `the listing's share is kept before each request of a pinned Programme`() {
        repeat(85) { ArteBudget(ledger) { now }.spend() }
        val next = "https://api.arte.tv/api/emac/v4/fr/web/zones/z/content?collectionId=RC-9&page=2"
        arte.on("/collections/RC-9/", arteCollectionPage("RC-9", "Tracks", "MAGAZINE", arteItem("1-001-A", "Sujet"))
            .replace("""parentCollections":[]}]""", """parentCollections":[]}],"pagination":{"links":{"next":"$next"}}"""))
        arte.on("zones/z/", """{"data":[${arteItem("1-002-A", "Autre")}],"pagination":{"links":{"next":"$next"}}}""")

        assertThrows(RefreshPausedException::class.java) {
            blocking { withContext(BackgroundWork) { provider().seasons(ShowId("arte:RC-9")) } }
        }
        assertThat(arte.urls).hasSize(ArteBudget.MAX_REQUESTS - ArteBudget.LISTING_RESERVE - 85)
        // The listing itself still has its share.
        arte.on("/zones/${ArteHttp.LISTING_ZONE}/", arteZone(arteItem("1-000-A", "Un film")))
        assertThat(blocking { provider().listing() }.shows).hasSize(1)
    }

    // ---- Review of PR 105 ----

    @Test
    fun `a title does not move the pins of a family Arte lately said has no collection`() {
        listing("HIS", arteItem("7-002-A", "Deux", "Le magazine"), arteItem("7-001-A", "Un", "Le magazine"))
        arte.on("/programs/7-002-A/", arteProgramPage(arteItem("7-002-A", "Deux", "Le magazine")))
        val before = pass().first().id
        now += 12 * 3_600_000L
        listing("HIS", arteItem("RC-7", "Le magazine", kind = "MAGAZINE"), arteItem("7-002-A", "Deux", "Le magazine"))
        val provider = provider()
        pass(provider)
        assertThat(blocking { provider.currentId(before) }).isEqualTo(before)
        assertThat(store.load().parents.getValue("7").collectionId).isNull()
    }

    @Test
    fun `a collection's title is known without a request once a page told it`() {
        arte.on("/collections/RC-9/", arteCollectionPage("RC-9", "Tracks", "MAGAZINE", arteItem("1-001-A", "Sujet")))
        val provider = provider()
        assertThat(blocking { provider.knownTitle(ShowId("arte:RC-9")) }).isNull()
        blocking { provider.seasons(ShowId("arte:RC-9")) }
        arte.urls.clear()
        assertThat(blocking { provider.knownTitle(ShowId("arte:RC-9")) }).isEqualTo("Tracks")
        assertThat(arte.urls).isEmpty()
    }

    @Test
    fun `a family keeps its id when a wholly new Épisode replaces the listed one`() {
        arte.fail("/programs/")
        listing("HIS", arteItem("131284-222-A", "Pourquoi le ciel est bleu"))
        val before = pass().single()
        now += 12 * 3_600_000L
        listing("HIS", arteItem("131284-223-A", "Pourquoi la mer est salée"))

        assertThat(pass().single().id).isEqualTo(before.id)
    }

    @Test
    fun `a family whose first Épisode expired opens on another member`() {
        listing("HIS", arteItem("7-002-A", "Deux", "Le magazine"), arteItem("7-001-A", "Un", "Le magazine"))
        arte.fail("/programs/")
        val provider = provider()
        val family = blocking { provider.shows(null) }.single().id
        assertThat(family).isEqualTo(ShowId("arte:7-002-A"))
        arte.failing.clear()
        // 7-002-A answers 404.
        arte.on("/programs/7-001-A/", arteProgramPage(arteItem("7-001-A", "Un", "Le magazine")))

        val seasons = blocking { provider.seasons(family) }

        assertThat(blocking { provider.episodes(seasons.single().id) }.map { it.id.value }).containsExactly("arte:7-001-A")
    }

    @Test
    fun `a Programme nobody knows any more is empty, not an error`() {
        val provider = provider()
        val seasons = blocking { provider.seasons(ShowId("arte:7-002-A")) }
        assertThat(blocking { provider.episodes(seasons.single().id) }).isEmpty()
    }

    @Test
    fun `a neighbour's collection is not the programme's`() {
        arte.on(
            "/programs/7-002-A/",
            arteProgramPage(arteItem("7-002-A", "Deux"), arteItem("8-001-A", "Voisin", parents = arteParent("RC-8", "Le voisin"))),
        )
        val provider = provider()
        blocking { provider.seasons(ShowId("arte:7-002-A")) }
        assertThat(store.load().parents["7"]?.collectionId).isNull()
        assertThat(arte.count("/collections/")).isEqualTo(0)
    }

    @Test
    fun `an id outside the pattern skips the item, not the listing`() {
        listing("HIS", arteItem("../7-001-A", "Piège"), arteItem("8-000-A", "Un film"))
        assertThat(pass().titles()).containsExactly("Un film")
    }

    @Test
    fun `a family listed under its collection's title leads there too`() {
        arte.fail("/programs/")
        listing("HIS", arteItem("7-002-A", "Deux", "Le magazine"), arteItem("7-001-A", "Un", "Le magazine"))
        val before = pass().single().id
        now += 12 * 3_600_000L
        listing("HIS", arteItem("RC-7", "Le magazine", kind = "MAGAZINE"), arteItem("7-003-A", "Trois", "Le magazine"), arteItem("7-002-A", "Deux", "Le magazine"))
        val provider = provider()

        assertThat(pass(provider).ids()).containsExactly("arte:RC-7")
        assertThat(blocking { provider.currentId(before) }).isEqualTo(ShowId("arte:RC-7"))
    }

    @Test
    fun `a pin no listing holds is read from its own page`() {
        arte.on("/collections/RC-9/", arteCollectionPage("RC-9", "Tracks", "MAGAZINE", arteItem("1-001-A", "Sujet")))
        arte.on("/programs/8-000-A/", arteProgramPage(arteItem("8-000-A", "Un film")))
        val provider = provider()

        val magazine = blocking { provider.show(ShowId("arte:RC-9")) }!!
        assertThat(magazine.title).isEqualTo("Tracks")
        assertThat(magazine.synopsis).isEqualTo("Tout sur Tracks")
        assertThat(magazine.genres).isEmpty()
        assertThat(blocking { provider.show(ShowId("arte:8-000-A")) }!!.title).isEqualTo("Un film")
        assertThat(blocking { provider.show(ShowId("arte:404-000-A")) }).isNull()
    }

    @Test
    fun `a festival or a theme claims no production`() {
        arte.on("/collections/RC-9/", arteCollectionPage("RC-9", "Un thème", "TOPIC", arteItem("1-001-A", "Sujet")))
        arte.on("/collections/RC-8/", arteCollectionPage("RC-8", "Tracks", "MAGAZINE", arteItem("2-001-A", "Sujet"), arteItem("3-001-A", "Live", genreId = ArteGenres.CONCERT)))
        val provider = provider()
        blocking { provider.seasons(ShowId("arte:RC-9")) }
        blocking { provider.seasons(ShowId("arte:RC-8")) }
        assertThat(store.load().parents.keys).containsExactly("2")
    }

    // ---- Direct ----

    @Test
    fun `an Épisode on air leads to its collection, asked once`() {
        arte.on("/programs/126166-001-A/", arteFixture("arte_program_parents.json"))
        val provider = provider()

        repeat(2) {
            assertThat(blocking { provider.unlistedId(ShowId("arte:126166-001-A")) }).isEqualTo(ShowId("arte:RC-028049"))
        }
        assertThat(arte.urls).hasSize(1)
        assertThat(blocking { provider.knownTitle(ShowId("arte:RC-028049")) }).isEqualTo("Westend Girl")
    }

    @Test
    fun `a programme on air without a page leads nowhere, asked once in half a day`() {
        val provider = provider()
        repeat(3) { assertThat(blocking { provider.unlistedId(ShowId("arte:999999-000-A")) }).isNull() }
        assertThat(arte.urls).hasSize(1)
    }

    @Test
    fun `a page that failed is left alone for an hour`() {
        arte.fail("/programs/999999-000-A/", ArteHttpException(503))
        val provider = provider()
        repeat(2) { runCatching { blocking { provider.unlistedId(ShowId("arte:999999-000-A")) } } }
        val asked = arte.urls.size
        assertThat(blocking { provider.unlistedId(ShowId("arte:999999-000-A")) }).isNull()
        assertThat(arte.urls).hasSize(asked)
    }

    @Test
    fun `a part on air is the Programme its parts are listed under`() {
        store.save(ArteLinks(groups = mapOf("g" to ArteLinks.Group("114174-001-A", listOf("114174-001-A", "114174-002-A"), now))))

        assertThat(blocking { provider().unlistedId(ShowId("arte:114174-002-A")) }).isEqualTo(ShowId("arte:114174-001-A"))
        assertThat(arte.urls).isEmpty()
    }
}
