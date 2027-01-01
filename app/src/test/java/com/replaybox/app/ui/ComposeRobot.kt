package com.replaybox.app.ui

import android.app.Dialog
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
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

    /** Android's text size becomes [scale] while the activity stays (ConfigChangesTest). */
    fun fontScale(scale: Float) {
        val activity = controller.get()
        val configuration = Configuration(activity.resources.configuration).apply { fontScale = scale }
        @Suppress("DEPRECATION") // What the system does to an activity it does not recreate.
        activity.resources.updateConfiguration(configuration, activity.resources.displayMetrics)
        activity.window.decorView.dispatchConfigurationChanged(configuration)
        settle()
    }

    /** What is left above and below the focused element, in dp. */
    fun focusedMargins(): Pair<Float, Float> {
        val content = controller.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        val root = content.getChildAt(0) as RootForTest
        val node = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            .single { it.config.getOrNull(SemanticsProperties.Focused) == true }
        val bounds = node.boundsInRoot
        return with(root.density) { bounds.top.toDp().value to (content.height - bounds.bottom).toDp().value }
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

    /** [code] on [dialog]'s own window, where the keys go while it shows. */
    fun press(dialog: Dialog, code: Int) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) dialog.dispatchKeyEvent(KeyEvent(action, code))
        settle()
    }

    /** [code] held for [ms] as the system repeats it, first after 400 ms then every 50; not released. */
    fun hold(code: Int, ms: Long) {
        repeats(code, 0..ms) { controller.get().dispatchKeyEvent(it) }
    }

    /** The same press going on for [ms] over [dialog], then released there. */
    fun keepHolding(dialog: Dialog, code: Int, ms: Long) {
        repeats(code, HELD_BEFORE..HELD_BEFORE + ms) { dialog.dispatchKeyEvent(it) }
        dialog.dispatchKeyEvent(KeyEvent(0, HELD_BEFORE + ms, KeyEvent.ACTION_UP, code, 0))
        settle()
    }

    private fun repeats(code: Int, held: LongRange, send: (KeyEvent) -> Unit) {
        val times = listOf(0L) + (400L..5_000L step 50)
        times.forEachIndexed { repeat, at ->
            if (at !in held) return@forEachIndexed
            send(KeyEvent(0, at, KeyEvent.ACTION_DOWN, code, repeat))
            settle()
        }
    }

    fun close() {
        recomposer.cancel()
        scope.cancel()
        controller.pause().stop().destroy()
    }

    private companion object {
        /** A press that already lasted this long when the dialog took over. */
        const val HELD_BEFORE = 750L
    }
}
