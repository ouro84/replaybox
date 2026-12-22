package com.replaybox.app.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.FakeProvider
import com.replaybox.core.data.blocking
import com.replaybox.core.model.Channel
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
                refreshHome(state, listOf(tf1, arte), full = true, empty = false, retried = false, onUnavailable = {}, onLoaded = {}) {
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
        refreshHome(
            state, listOf(tf1, arte), full = true, empty = empty, retried = false, onUnavailable = { said += 1 }, onLoaded = {},
        ) { it.size }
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

    /** What happened, in order: each part asked, and each time Home takes the focus. */
    private suspend fun steps(retried: Boolean, down: Set<String>, empty: Boolean = true): List<String> {
        val steps = ArrayList<String>()
        refreshHome(
            state, listOf(tf1, arte), full = true, empty = empty, retried = retried,
            onUnavailable = {}, onLoaded = { steps += "focus" },
        ) { part ->
            steps += part.map { it.channel.id }
            part.count { it.channel.id in down }
        }
        return steps
    }

    @Test
    fun `after « Réessayer » the focus comes once, before Arte is asked`() = blocking<Unit> {
        assertThat(steps(retried = true, down = emptySet())).containsExactly("tf1", "focus", "arte").inOrder()
        assertThat(steps(retried = true, down = setOf("arte"))).containsExactly("tf1", "focus", "arte").inOrder()
    }

    @Test
    fun `with every other Chaîne down the focus comes with Arte`() = blocking<Unit> {
        assertThat(steps(retried = true, down = setOf("tf1"))).containsExactly("tf1", "arte", "focus").inOrder()
        assertThat(steps(retried = true, down = setOf("tf1", "arte"))).containsExactly("tf1", "arte").inOrder()
    }

    @Test
    fun `a refresh nobody asked for takes the focus only from « Catalogue indisponible »`() = blocking<Unit> {
        assertThat(steps(retried = false, down = emptySet())).containsExactly("tf1", "arte").inOrder()
        assertThat(steps(retried = false, down = setOf("tf1"))).containsExactly("tf1", "arte", "focus").inOrder()
        state.unavailable = false
        assertThat(steps(retried = false, down = setOf("tf1"), empty = false)).containsExactly("tf1", "arte").inOrder()
    }
}
