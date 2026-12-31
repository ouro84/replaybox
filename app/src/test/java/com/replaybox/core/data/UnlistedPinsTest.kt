package com.replaybox.core.data

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.model.Channel
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.Genre
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.Show
import com.replaybox.core.model.ShowId
import com.replaybox.core.profile.Profiles
import com.replaybox.provider.api.UnreachableException
import org.junit.Test
import java.io.IOException

/** France TV: a Programme may have its page and be in no listing (« Meurtres au paradis », issue #110). */
class UnlistedPinsTest {
    private val dao = FakeCatalogDao()
    private var now = 1_000_000_000_000L
    private val catalog = CatalogStore(dao) { now }
    private val ids = listOf("france-2", "france-5")

    private fun chaine(id: String, vararg shows: Show, page: Show? = null, homes: Map<String, String> = emptyMap()) =
        FakeProvider(channel = Channel(id, id), showsResult = shows.toList(), keepsUnlistedPins = true, showResult = page, homes = homes)

    private fun pin(id: String) = blocking { dao.putFavorite(Profiles.FOYER_ID, id, now) }

    private fun favorites() = blocking { catalog.favoriteChannelShows(ids).map { it.show.title to it.channelId } }

    @Test
    fun `a pin no listing holds is read from its page, on its own Chaine, and stays`() = blocking<Unit> {
        pin("m")
        val france2 = chaine("france-2", show("a", "A"), page = show("m", "Meurtres"), homes = mapOf("m" to "france-5"))
        val france5 = chaine("france-5", show("b", "B"))
        catalog.refreshListings(listOf(france2, france5))

        catalog.refreshPinned(ids, { france2 })
        assertThat(favorites()).containsExactly("Meurtres" to "france-5")

        // The next launch lists the same Programmes, still without it.
        catalog.refreshListings(listOf(france2, france5))
        catalog.adoptHousehold(ids) { france2 }
        assertThat(favorites()).containsExactly("Meurtres" to "france-5")
        assertThat(france2.showCalls).isEqualTo(1)
    }

    @Test
    fun `a listed Programme that leaves the listing stays while pinned, with its Genres`() = blocking<Unit> {
        catalog.refreshListings(listOf(chaine("france-2", show("m", "Meurtres", Genre.SERIES), show("w", "Vu"))))
        catalog.toggleFavorite(ShowId("m"))
        catalog.saveProgress(EpisodeId("e"), 600, 3_000, ProgressContext(ShowId("w"), "Vu", "É", null))

        catalog.refreshListings(listOf(chaine("france-2", show("a", "A"))))
        // What was only watched leaves, as before.
        assertThat(dao.shows("france-2").map { it.id.value }).containsExactly("a", "m")
        assertThat(dao.shows("france-2").single { it.id.value == "m" }.genres).containsExactly(Genre.SERIES)

        catalog.toggleFavorite(ShowId("m"))
        catalog.refreshListings(listOf(chaine("france-2", show("a", "A"))))
        assertThat(dao.shows("france-2").map { it.id.value }).containsExactly("a")
    }

    @Test
    fun `a pin without a page any more is asked again half a day later, not at each visit`() = blocking<Unit> {
        pin("gone")
        val france2 = chaine("france-2", show("a", "A"))
        catalog.refreshListings(listOf(france2))

        repeat(3) { catalog.refreshPinned(ids, { france2 }) }
        assertThat(france2.showCalls).isEqualTo(1)
        now += CatalogStore.TTL_MS
        catalog.refreshPinned(ids, { france2 })
        assertThat(france2.showCalls).isEqualTo(2)
    }

    @Test
    fun `without a network one pin is tried, and the next visit asks again`() = blocking<Unit> {
        pin("m")
        pin("n")
        var error: Exception? = UnreachableException("down")
        var asked = 0
        val france2 = failing({ asked++ }) { error }
        catalog.refreshListings(listOf(france2))
        catalog.refreshPinned(ids, { france2 })
        assertThat(favorites()).isEmpty()
        assertThat(asked).isEqualTo(1)

        error = null
        catalog.refreshPinned(ids, { france2 })
        assertThat(favorites()).hasSize(2)
    }

    @Test
    fun `a page that answers with an error is left alone for an hour, and holds up no other pin`() = blocking<Unit> {
        pin("m")
        pin("n")
        var asked = 0
        val france2 = failing({ asked++ }) { IOException("HTTP 500") }
        catalog.refreshListings(listOf(france2))
        repeat(3) { catalog.refreshPinned(ids, { france2 }) }
        assertThat(asked).isEqualTo(2)

        now += CatalogStore.FAILED_PIN_MS
        catalog.refreshPinned(ids, { france2 })
        assertThat(asked).isEqualTo(4)
    }

    @Test
    fun `a pin read from its page keeps its Genres`() = blocking<Unit> {
        pin("m")
        val france2 = chaine("france-2", show("a", "A"), page = show("m", "Meurtres", Genre.SERIES))
        catalog.refreshListings(listOf(france2))
        catalog.refreshPinned(ids, { france2 })
        assertThat(dao.shows("france-2").single { it.id.value == "m" }.genres).containsExactly(Genre.SERIES)
    }

    private fun failing(onAsk: () -> Unit, error: () -> Exception?) =
        object : com.replaybox.provider.api.Provider by chaine("france-2", show("a", "A")) {
            override suspend fun show(id: ShowId): Show {
                onAsk()
                error()?.let { throw it }
                return show(id.value, id.value)
            }
        }
}
