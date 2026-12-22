package com.replaybox.app.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import java.time.Duration

/**
 * One Compose screen under Robolectric, driven by D-pad keys. Compose's own frame clock keeps the
 * first test's Choreographer, dead in the next ones: this one is new for each test, and [settle]
 * makes its frames. Call [close] after the test.
 */
internal class ComposeRobot {
    private val frames = BroadcastFrameClock()
    private val ui = Handler(Looper.getMainLooper()).asCoroutineDispatcher() + frames
    private val scope = CoroutineScope(ui)
    private val recomposer = Recomposer(ui)
    private val controller: ActivityController<ComponentActivity>

    init {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    }

    fun show(content: @Composable () -> Unit) {
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        controller.get().setContent(recomposer) { content() }
        settle()
    }

    /** One second of frames. */
    fun settle() = repeat(60) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        frames.sendFrame(SystemClock.uptimeMillis() * 1_000_000)
    }

    /** [ms] of timers, without the frames in between. */
    fun elapse(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        settle()
    }

    fun press(code: Int) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) controller.get().dispatchKeyEvent(KeyEvent(action, code))
        settle()
    }

    fun close() {
        recomposer.cancel()
        scope.cancel()
        controller.pause().stop().destroy()
    }
}
