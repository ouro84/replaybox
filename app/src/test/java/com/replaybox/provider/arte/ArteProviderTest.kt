package com.replaybox.provider.arte

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.blocking
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.provider.api.ContentUnavailableException
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class ArteProviderTest {
    private val arte = FakeArte()
    private val store = InMemoryArteLinksStore()
    private var now = ARTE_NOW.toEpochMilli()

    private fun provider(store: ArteLinksStore = this.store) =
        ArteProvider(ArteHttp(arte, retryDelayMs = 0), store) { now }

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

        val shows = blocking { provider().shows(null) }

        assertThat(arte.urls).hasSize(30)
        assertThat(arte.mostParallel).isAtMost(4)
        assertThat(shows.ids()).containsExactly("arte:1-000-A")
    }

    @Test
    fun `the real Séries page shows each collection once and its Épisodes nowhere else`() {
        arte.on("category=SER&page=1", arteFixture("arte_zone_series_page1.json"))
        arte.on("/zones/${ArteHttp.LISTING_ZONE}/", EMPTY_ZONE)
        arte.on("/programs/133087-", arteFixture("arte_program_two_parts.json"))

        val shows = blocking { provider().shows(null) }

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

        val shows = blocking { provider().shows(null) }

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

        assertThat(blocking { provider().shows(null) }.titles()).containsExactly("Un film")
    }

    @Test
    fun `Jeunesse is exclusive`() {
        val item = arteItem("1-000-A", "ARTE Journal Junior")
        arte.on("category=ACT", arteZone(item)).on("/zones/${ArteHttp.LISTING_ZONE}/", EMPTY_ZONE)

        val show = blocking { provider().shows(null) }.single()

        assertThat(com.replaybox.core.model.Genres.canonical(show).genres).containsExactly(Genre.YOUTH)
    }

    @Test
    fun `an Épisode's collection is found, described, and never asked again`() {
        listing("CIN", arteItem("092096-035-A", "Les Beach Boys au cinéma", "Blow up"), arteItem("130432-081-A", "Génération Chalamet", "Blow up"))
        arte.on("/programs/092096-", arteFixture("arte_program_magazine_episode.json"))
        arte.on("/programs/130432-", arteFixture("arte_program_magazine_episode.json"))
        arte.on("/collections/RC-014095/", arteFixture("arte_collection_magazine.json"))

        val show = blocking { provider().shows(null) }.single()

        assertThat(show.id).isEqualTo(ShowId("arte:RC-014095"))
        assertThat(show.title).isEqualTo("Blow up")
        assertThat(show.synopsis).contains("Luc Lagier")
        assertThat(show.posterUrl).contains("ReHWnVfTCCEsDTAS8QTgSN/500x750?type=TEXT")
        arte.urls.clear()

        // A new process, twelve hours later: the listing only.
        now += 12 * 3_600_000L
        assertThat(blocking { provider().shows(null) }.ids()).containsExactly("arte:RC-014095")
        assertThat(arte.urls).hasSize(30)
    }

    @Test
    fun `one answer serves every production the collection's name appears on`() {
        val items = (1..12).map { arteItem("$it-001-A", "Sujet $it", "Tracks") }
        listing("DEC", *items.toTypedArray())
        (1..12).forEach { arte.on("/programs/$it-001-A/", arteProgramPage(arteItem("$it-001-A", "Sujet $it", "Tracks", parents = arteParent("RC-9", "Tracks")))) }
        arte.on("/collections/RC-9/", arteCollectionPage("RC-9", "Tracks", "MAGAZINE"))

        assertThat(blocking { provider().shows(null) }.ids()).containsExactly("arte:RC-9")
        assertThat(arte.count("/programs/")).isAtMost(4)
    }

    @Test
    fun `questions are bounded, and the families left are shown all the same`() {
        val items = (1..80).flatMap { listOf(arteItem("$it-002-A", "Sujet $it b"), arteItem("$it-001-A", "Sujet $it a")) }
        listing("HIS", *items.toTypedArray())
        (1..80).forEach { arte.on("/programs/$it-002-A/", arteProgramPage(arteItem("$it-002-A", "Sujet $it b", parents = arteParent("RC-$it", "Série $it")))) }
        (1..80).forEach { arte.on("/collections/RC-$it/", arteCollectionPage("RC-$it", "Série $it", "TV_SERIES")) }

        val shows = blocking { provider().shows(null) }

        assertThat(arte.urls.size).isEqualTo(30 + ArteProvider.MAX_QUESTIONS)
        // One Programme per family, known or not: none hidden, none split.
        assertThat(shows).hasSize(80)
        assertThat(shows.titles()).contains("Série 1")
        assertThat(shows.titles()).contains("Sujet 80 b")

        arte.urls.clear()
        repeat(6) {
            now += 12 * 3_600_000L
            blocking { provider().shows(null) }
        }
        assertThat(blocking { provider().shows(null) }.titles()).containsExactlyElementsIn((1..80).map { "Série $it" })
        assertThat(arte.count("/programs/")).isAtMost(80)
    }

    @Test
    fun `a failing question never fails the listing and ends the questions`() {
        listing("HIS", *(1..40).map { arteItem("$it-001-A", "Sujet $it") }.toTypedArray())
        arte.fail("/programs/", ArteHttpException(429))

        assertThat(blocking { provider().shows(null) }).hasSize(40)
        assertThat(arte.count("/programs/")).isEqualTo(4)
    }

    @Test
    fun `a family keeps its id when newer Épisodes arrive`() {
        arte.fail("/programs/")
        listing("HIS", arteItem("7-002-A", "Deux", "Le magazine"), arteItem("7-001-A", "Un", "Le magazine"))
        val before = blocking { provider().shows(null) }.single()
        now += 12 * 3_600_000L
        listing("HIS", arteItem("7-003-A", "Trois", "Le magazine"), arteItem("7-002-A", "Deux", "Le magazine"))

        val after = blocking { provider().shows(null) }.single()

        assertThat(before.title).isEqualTo("Le magazine")
        // The member's poster says « Deux »: the app draws the title itself.
        assertThat(before.posterUrl).isNull()
        assertThat(after.id).isEqualTo(before.id)
    }

    @Test
    fun `a page that fails fails the refresh, and the next one asks only for what is missing`() {
        arte.on("/zones/${ArteHttp.LISTING_ZONE}/", arteZone(arteItem("1-000-A", "Un film")))
        arte.fail("category=CPO&page=2")
        val provider = provider()
        assertThrows(IOException::class.java) { blocking { provider.shows(null) } }
        val answered = arte.urls.filter { "category=CPO&page=2" !in it }.toSet()
        arte.failing.clear()
        arte.urls.clear()

        blocking { provider.shows(null) }

        assertThat(arte.urls.size).isLessThan(30)
        assertThat(answered.size + arte.urls.size).isAtLeast(30)
    }

    @Test
    fun `an empty answer everywhere is a failure, never an empty listing`() {
        assertThrows(IOException::class.java) { blocking { provider().shows(null) } }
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
    fun `opening a family shows its whole collection under the id it was listed with`() {
        arte.on("/programs/098037-001-A/", arteFixture("arte_program_mini_series_episode.json"))
        arte.on("/collections/RC-021790/", arteFixture("arte_collection_mini_series.json"))
        val provider = provider()

        val seasons = blocking { provider.seasons(ShowId("arte:098037-001-A")) }

        assertThat(seasons.single().showId).isEqualTo(ShowId("arte:098037-001-A"))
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

    // ---- Review of PR 105 ----

    @Test
    fun `a family keeps its id when a wholly new Épisode replaces the listed one`() {
        arte.fail("/programs/")
        listing("HIS", arteItem("131284-222-A", "Pourquoi le ciel est bleu"))
        val before = blocking { provider().shows(null) }.single()
        now += 12 * 3_600_000L
        listing("HIS", arteItem("131284-223-A", "Pourquoi la mer est salée"))

        assertThat(blocking { provider().shows(null) }.single().id).isEqualTo(before.id)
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
        assertThat(blocking { provider().shows(null) }.titles()).containsExactly("Un film")
    }
}
