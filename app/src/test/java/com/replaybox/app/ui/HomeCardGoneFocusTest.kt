package com.replaybox.app.ui

import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.tv.foundation.lazy.list.TvLazyListState
import androidx.tv.foundation.lazy.list.items
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.GenreRail
import com.replaybox.core.data.show
import com.replaybox.core.model.ChannelShow
import com.replaybox.core.model.Genre
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Issue #158: a Favori removed on its page, then Back: Home has the focus somewhere. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi-dpad")
class HomeCardGoneFocusTest {
    private var data by mutableStateOf(home("a", "b", "c"))
    private var focusKey by mutableStateOf<String?>(null)
    private val requesters = HashMap<String, FocusRequester>()
    private val gone = mutableListOf<String?>()
    private var hasFocus = false
    private val robot = ComposeRobot()

    @After
    fun close() = robot.close()

    private fun entry(id: String) = ChannelShow(show(id, id), "tf1")

    private fun home(vararg favorites: String, genres: List<GenreRail> = emptyList()) =
        HomeData(upNext = emptyList(), favorites = favorites.map(::entry), genres = genres, stale = null)

    private fun showFavorites() {
        robot.show {
            OnFocusedCardGone(focusKey, data, { hasFocus }) { next ->
                gone += next
                focusKey = next
                next?.let { requesters.getValue(it).requestFocus() }
            }
            Column(Modifier.onFocusChanged { hasFocus = it.hasFocus }) {
                Rail("Favoris", remember { TvLazyListState() }) {
                    items(data.favorites, key = { it.show.id.value }) { entry ->
                        val key = "fav:${entry.show.id.value}"
                        PanelButton(entry.show.title, null, requesters.getOrPut(key) { FocusRequester() }, onFocused = { focusKey = key }) {}
                    }
                }
            }
        }
        requesters.getValue("fav:a").requestFocus()
        robot.settle()
    }

    @Test
    fun `the card that took its place has the focus`() {
        showFavorites()
        data = home("b", "c")
        robot.settle()

        assertThat(gone).containsExactly("fav:b")
        assertThat(focusKey).isEqualTo("fav:b")
        assertThat(hasFocus).isTrue()
    }

    @Test
    fun `the last card gone leaves the focus to the one before, and the only one to the billboard`() {
        showFavorites()
        robot.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        robot.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertThat(focusKey).isEqualTo("fav:c")

        data = home("a", "b")
        robot.settle()
        assertThat(focusKey).isEqualTo("fav:b")

        data = home()
        robot.settle()
        assertThat(gone).containsExactly("fav:b", null).inOrder()
    }

    @Test
    fun `another card gone leaves the focus alone`() {
        showFavorites()
        data = home("a", "c")
        robot.settle()

        assertThat(gone).isEmpty()
        assertThat(focusKey).isEqualTo("fav:a")
        assertThat(hasFocus).isTrue()
    }

    @Test
    fun `each rail looks in its own cards, « À suivre » leaves it to the billboard`() {
        val series = GenreRail(Genre.SERIES, listOf(entry("a"), entry("b")), hasMore = true)
        val before = railCards(home("a", genres = listOf(series)))
        val after = railCards(home("a", genres = listOf(series.copy(shows = listOf(entry("a"))))))

        assertThat(cardInPlaceOf("genre:SERIES:b", before, after)).isEqualTo("more:SERIES")
        assertThat(cardInPlaceOf("upnext:a", mapOf(RAIL_UP_NEXT to listOf("upnext:a", "upnext:b")), mapOf(RAIL_UP_NEXT to listOf("upnext:b")))).isNull()
        assertThat(cardInPlaceOf("fav:unknown", before, after)).isNull()
    }
}
