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

    @Test
    fun `a tile without a label takes the Genre its list agrees on`() {
        val film = setOf(Genre.MOVIES)
        val series = setOf(Genre.SERIES)

        assertThat(genres(listOf(tile("1", film), tile("2", film), tile("3")))["3"]).isEqualTo(film)
        assertThat(genres(listOf(tile("1", film), tile("2", series), tile("3")))["3"]).isEmpty()
        assertThat(genres(listOf(tile("1", film), tile("2", emptySet()), tile("3")))["3"]).isEmpty()
        assertThat(genres(listOf(tile("3")))["3"]).isEmpty()
        // Its own label wins, wherever it is.
        assertThat(genres(listOf(tile("1", film), tile("3")), listOf(tile("3", series), tile("4", film)))["3"]).isEqualTo(series)
        // A mixed list first, a clear one next.
        assertThat(genres(listOf(tile("1", film), tile("2", series), tile("3")), listOf(tile("1", film), tile("3")))["3"]).isEqualTo(film)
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
