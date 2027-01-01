package com.replaybox.provider.rmc

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.Genre
import com.replaybox.core.model.ShowId
import org.junit.Test
import java.time.Instant

class RmcCatalogueTest {

    private val now = Instant.parse("2027-01-01T12:00:00Z")

    private fun tile(id: String, genres: Set<Genre>? = null, until: Instant? = null, portrait: String? = null, square: String? = null) =
        RmcTile(ShowId("rmc:$id"), "T$id", null, portrait, square, null, genres, null, until)

    private fun rail(title: String, total: Int, list: String?, vararg ids: String) =
        RmcRail(title, ids.map { tile(it) }, ids.size, total, list?.let { "/page?page_type=mosaique&page_id=$it&mosaique_page_id=$title" })

    @Test
    fun `the whole lists read first are « Tous les programmes », then the longest`() {
        val rails = listOf(
            rail("Crimes", 36, "a", "1"), rail("Documentaires", 225, "b", "2"), rail("Tous les programmes", 30, "c", "3"),
            rail("Films", 107, "d", "4"), rail("Tous les programmes", 277, "e", "5"),
        )

        assertThat(RmcCatalogue.lists(rails, 10).map { it.total }).containsExactly(277, 30, 225, 107, 36).inOrder()
        assertThat(RmcCatalogue.lists(rails, 2).map { it.total }).containsExactly(277, 30).inOrder()
    }

    @Test
    fun `a list shown whole, without an address or without a Programme is not read`() {
        val rails = listOf(rail("Whole", 1, "a", "1"), rail("No address", 90, null, "2"), rail("Chaînes", 90, "c"))

        assertThat(RmcCatalogue.lists(rails, 10)).isEmpty()
    }

    @Test
    fun `the same list on two pages is read once`() {
        val rails = listOf(
            rail("accueil", 644, "a", "1", "2"), rail("documentaires", 643, "b", "2", "1"),
            rail("fiction", 150, "c", "3"), rail("rmc-life", 149, "c", "4"),
        )

        assertThat(RmcCatalogue.lists(rails, 10).map { it.title }).containsExactly("accueil", "fiction").inOrder()
    }

    private fun genres(vararg rails: List<RmcTile>) =
        RmcCatalogue.shows(rails.map { RmcRail("", it, it.size, it.size, null) }, now).associate { it.id.value.removePrefix("rmc:") to it.genres }

    private val film = setOf(Genre.MOVIES)
    private val series = setOf(Genre.SERIES)

    /** [count] labelled tiles, then the « bare » one. */
    private fun list(count: Int, vararg odd: Set<Genre>, genre: Set<Genre> = film) =
        List(count) { tile("${genre.first()}$it", genre) } + odd.mapIndexed { i, it -> tile("odd$i", it) } + tile("bare")

    @Test
    fun `a tile without a label takes the Genre most of its list has`() {
        assertThat(genres(list(5))["bare"]).isEqualTo(film)
        assertThat(genres(list(14, series))["bare"]).isEqualTo(film)
        assertThat(genres(list(4, series))["bare"]).isEqualTo(film)
        // A label without a known Genre counts against.
        assertThat(genres(list(4, emptySet()))["bare"]).isEqualTo(film)
        assertThat(genres(list(4, emptySet(), series))["bare"]).isEmpty()
        // Too few to tell, even when all agree.
        assertThat(genres(list(4))["bare"]).isEmpty()
        assertThat(genres(list(4) + list(4))["bare"]).isEmpty()
        assertThat(genres(listOf(tile("bare")))["bare"]).isEmpty()
        // Its own label wins, wherever it is; a mixed list leaves the next one to tell.
        assertThat(genres(list(5), listOf(tile("bare", series)))["bare"]).isEqualTo(series)
        assertThat(genres(list(5, series, series), list(5, genre = series))["bare"]).isEqualTo(series)
    }

    private fun named(id: String, title: String, video: String? = null, genres: Set<Genre>? = null) =
        tile(id, genres).copy(title = title, video = video)

    private fun shows(vararg rails: List<RmcTile>) = RmcCatalogue.shows(rails.map { RmcRail("", it, it.size, it.size, null) }, now)

    private fun titles(vararg rails: List<RmcTile>) = shows(*rails).map { it.id.value.removePrefix("rmc:") to it.title }

    @Test
    fun `one title and one video are one Programme, under its ordinary id`() {
        assertThat(titles(listOf(named("BFM_GOOD_01", "Good Morning Business", "9")), listOf(named("12", "Good morning business", "9"))))
            .containsExactly("12" to "Good morning business")
        assertThat(titles(listOf(named("1", "A", "9"), named("2", "B", "9")))).hasSize(2)
    }

    @Test
    fun `different Programmes of one list under one title are numbered in its order`() {
        val list = listOf(named("3", "7 à la maison"), named("1", "7 à la maison"), named("2", "Une autre"), named("4", "7 à la maison"))

        assertThat(titles(list)).containsExactly(
            "3" to "7 à la maison", "1" to "7 à la maison (2)", "2" to "Une autre", "4" to "7 à la maison (3)",
        ).inOrder()
        // The order of their first list stays, and a page alone in its own gets no number.
        assertThat(titles(list, list.reversed(), listOf(named("5", "7 à la maison", "9"))).toMap()).containsAtLeast(
            "1", "7 à la maison (2)", "4", "7 à la maison (3)", "5", "7 à la maison",
        )
    }

    @Test
    fun `the pages of a series share the Genre of the one that says it`() {
        val shows = shows(listOf(named("1", "7 à la maison", "9", series)), listOf(named("2", "7 à la maison"), named("3", "7 à la maison")))

        assertThat(shows.map { it.genres }.distinct()).containsExactly(series)
    }

    @Test
    fun `a Programme is told by its own tile, not by the one of an Episode`() {
        val episode = named("1", "Volume 6").copy(own = false, synopsis = "one Épisode", portrait = "episode", availableUntil = now.minusSeconds(1))
        val own = named("1", "Le grand bêtisier").copy(portrait = "own")

        val show = shows(listOf(episode), listOf(own)).single()
        assertThat(show.title).isEqualTo("Le grand bêtisier")
        assertThat(show.posterUrl).isEqualTo("own")
        assertThat(show.synopsis).isNull()
        // Another tile with the same title completes it, and is better than nothing when it is alone.
        assertThat(shows(listOf(episode), listOf(own), listOf(own.copy(own = false, synopsis = "text"))).single().synopsis).isEqualTo("text")
        assertThat(shows(listOf(episode.copy(availableUntil = null))).single().title).isEqualTo("Volume 6")
    }

    @Test
    fun `a Programme is listed once, with the best of its tiles`() {
        val shows = RmcCatalogue.shows(
            listOf(
                RmcRail("", listOf(tile("1", square = "square").copy(landscape = "wide", synopsis = "text")), 1, 1, null),
                RmcRail("", listOf(tile("2"), tile("1", portrait = "tall").copy(broadcastAt = now)), 2, 2, null),
            ),
            now,
        )

        assertThat(shows.map { it.id.value }).containsExactly("rmc:1", "rmc:2").inOrder()
        assertThat(shows[0].posterUrl).isEqualTo("tall")
        assertThat(shows[0].backdropUrl).isEqualTo("wide")
        assertThat(shows[0].synopsis).isEqualTo("text")
        assertThat(shows[0].recencyAt).isEqualTo(now.toEpochMilli())
        assertThat(shows[1].recencyAt).isNull()
    }

    @Test
    fun `a landscape is better than no poster, until a portrait comes`() {
        val wide = tile("1").copy(landscape = "wide")
        assertThat(shows(listOf(wide)).single().posterUrl).isEqualTo("wide")
        assertThat(shows(listOf(wide), listOf(tile("1", portrait = "tall"))).single().posterUrl).isEqualTo("tall")
    }

    @Test
    fun `a square is better than no poster`() {
        assertThat(RmcCatalogue.shows(listOf(RmcRail("", listOf(tile("1", square = "square")), 1, 1, null)), now).single().posterUrl).isEqualTo("square")
    }

    @Test
    fun `a film past its end is not listed`() {
        val rail = RmcRail("", listOf(tile("1", until = now.minusSeconds(1)), tile("2", until = now.plusSeconds(1))), 2, 2, null)

        assertThat(RmcCatalogue.shows(listOf(rail), now).map { it.id.value }).containsExactly("rmc:2")
    }

    @Test
    fun `the pages leave room for the lists`() {
        assertThat(RmcCatalogue.PAGES).hasSize(14)
        assertThat(RmcCatalogue.PAGES).containsNoDuplicates()
        assertThat(RmcCatalogue.MAX_REQUESTS).isEqualTo(40)
    }
}
