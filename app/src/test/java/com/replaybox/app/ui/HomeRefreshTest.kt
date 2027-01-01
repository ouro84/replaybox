package com.replaybox.app.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.FakeProvider
import com.replaybox.core.data.GenreRail
import com.replaybox.core.data.blocking
import com.replaybox.core.data.show
import com.replaybox.core.model.Channel
import com.replaybox.core.model.ChannelShow
import com.replaybox.core.model.Genre
import com.replaybox.core.model.LiveChannelId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeRefreshTest {
    private val tf1 = FakeProvider(channel = Channel("tf1", "TF1"))
    private val arte = FakeProvider(channel = Channel("arte", "Arte"), listingMaxAgeMs = 1)
    private val state = HomeUiState()

    @Test
    fun `leaving Home while Arte loads does not refresh the others again`() = blocking<Unit> {
        coroutineScope {
            val slow = CompletableDeferred<Unit>()
            val home = launch(start = CoroutineStart.UNDISPATCHED) {
                refreshHome(state, listOf(tf1, arte), full = true, empty = false, onUnavailable = {}) {
                    if (arte in it) slow.await()
                    0
                }
            }
            home.cancelAndJoin()
        }
        assertThat(state.refreshed).isTrue()
        assertThat(state.refreshedChannels).containsExactly("tf1")
    }

    private suspend fun offline(empty: Boolean): Int {
        var said = 0
        refreshHome(state, listOf(tf1, arte), full = true, empty = empty, onUnavailable = { said += 1 }) { it.size }
        return said
    }

    @Test
    fun `an empty Home says at once that nothing answers, and still does when it comes back`() = blocking<Unit> {
        assertThat(offline(empty = true)).isEqualTo(1)
        assertThat(state.unavailable).isTrue()
    }

    @Test
    fun `a Home with something to show keeps its focus`() = blocking<Unit> {
        assertThat(offline(empty = false)).isEqualTo(0)
    }

    private fun home(vararg genres: Genre) =
        HomeData(
            upNext = emptyList(),
            favorites = emptyList(),
            genres = genres.map { GenreRail(it, listOf(ChannelShow(show("s", "S", it), "tf1")), hasMore = false) },
            stale = null,
        )

    @Test
    fun `back on Home, what left « À suivre » and Favoris goes at once, the Genre rails stay meanwhile`() {
        val pinned = home().copy(favorites = listOf(ChannelShow(show("p", "P"), "m6")))
        val before = pinned.copy(genres = home(Genre.SERIES).genres)
        assertThat(homeMeanwhile(home(), shown = before, carried = null)).isEqualTo(home(Genre.SERIES))

        // The first read: nothing until there is something, else the rails of the Profil before.
        assertThat(homeMeanwhile(home(), shown = null, carried = null)).isNull()
        assertThat(homeMeanwhile(pinned, shown = null, carried = null)).isEqualTo(pinned)
        assertThat(homeMeanwhile(home(), shown = null, carried = before.genres)).isEqualTo(home(Genre.SERIES))
    }

    private fun run(data: HomeData, retries: Int) = homeFocusRun(data, hasBillboard = false, refocus = 0, retries, focusLocked = false)

    @Test
    fun `« Réessayer » gives the focus once, with the first Chaîne that loads`() {
        val before = run(home(), retries = 0)
        // Skeletons: nothing to focus yet.
        assertThat(run(home(), retries = 1)).isEqualTo(before)
        val loaded = run(home(Genre.SERIES), retries = 1)
        assertThat(loaded).isNotEqualTo(before)
        // Arte's rails come later: the viewer may have moved by then.
        assertThat(run(home(Genre.SERIES, Genre.DOCUMENTARY), retries = 1)).isEqualTo(loaded)
    }

    @Test
    fun `a refresh nobody asked for is no reason to place the focus`() {
        assertThat(run(home(Genre.SERIES), retries = 0)).isEqualTo(run(home(), retries = 0))
    }

    @Test
    fun `the focus goes to the billboard, unless the viewer is on a card of « En direct »`() {
        val live = liveKey(LiveChannelId("france-2"))
        assertThat(homeFocusKeys(null, hasBillboard = true, firstCard = live).first()).isEqualTo("cta:primary")
        assertThat(homeFocusKeys(null, hasBillboard = false, firstCard = live).first()).isEqualTo(live)
        assertThat(homeFocusKeys(live, hasBillboard = true, firstCard = "genre:SERIES:s").first()).isEqualTo(live)
    }
}
