package com.replaybox.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.data.LiveCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/** The Direct is asked only while a screen shows it and the app is in the foreground. */
@RunWith(AndroidJUnit4::class)
class KeepLiveFreshTest {

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }

    private var now = 0L
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    /** No programme: due again every minute. */
    private val source = FakeLiveSource("test", listOf(liveChannel(2, title = null)))
    private val live = liveCatalog(scope, source, elapsed = { now })
    private val owner = Owner()
    private var shown by mutableStateOf(true)
    private val robot = ComposeRobot()

    @After
    fun close() {
        robot.close()
        scope.cancel()
    }

    private fun minutes(count: Int) = repeat(count) {
        now += LiveCatalog.MIN_REFRESH_MS
        robot.elapse(LiveCatalog.MIN_REFRESH_MS)
    }

    @Test
    fun `no request in the background nor once the screen left, one at once on return`() {
        robot.show { CompositionLocalProvider(LocalLifecycleOwner provides owner) { if (shown) KeepLiveFresh(live) } }
        assertThat(source.requests).isEqualTo(1)
        minutes(2)
        assertThat(source.requests).isEqualTo(3)

        owner.registry.currentState = Lifecycle.State.CREATED
        minutes(5)
        assertThat(source.requests).isEqualTo(3)

        owner.registry.currentState = Lifecycle.State.RESUMED
        robot.settle()
        assertThat(source.requests).isEqualTo(4)

        shown = false
        robot.settle()
        minutes(5)
        assertThat(source.requests).isEqualTo(4)
    }
}
