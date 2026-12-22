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
}
