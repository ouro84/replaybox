package com.replaybox.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.replaybox.core.data.LiveCatalog
import com.replaybox.core.model.LiveChannelId
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Whether digits open a Chaîne from the screen on [top]: Home and « Direct », the live player having
 * its own. [covered]: the start-up screen or « Qui regarde ? » is over it.
 */
internal fun dialsFrom(top: Screen, covered: Boolean): Boolean = !covered && (top is Screen.Home || top is Screen.LiveChannels)

/**
 * The screens in [content], over which a TNT number may be typed ([LiveDial]): over [screen], whatever
 * identifies the one shown, null where digits do nothing. A number belongs to its screen. The
 * keys are read before the screen's own: OK opens the number, never the card that has the focus.
 * [live] is null until the Direct is read from the device: digits do nothing yet.
 */
@Composable
internal fun LiveDialHost(
    screen: Any?,
    live: LiveCatalog?,
    onOpen: (LiveChannelId) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val opens by rememberUpdatedState(onOpen)
    val dial = remember(live) {
        live?.let { catalog -> LiveDial(scope, catalog.tntNumbers, catalog::numbered, catalog::byNumber) { opens(it.id) } }
    }
    val typed by remember(dial) { dial?.state ?: MutableStateFlow(null) }.collectAsState()
    // Another screen, or the app left: a number still typed opens nothing behind it.
    LaunchedEffect(dial, screen) { dial?.clear() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(dial, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                awaitCancellation()
            } finally {
                dial?.clear()
            }
        }
    }
    Box(
        modifier.onPreviewKeyEvent { event ->
            val native = event.nativeKeyEvent
            dial?.onKey(native.keyCode, event.type == KeyEventType.KeyDown, native.repeatCount, accepts = screen != null) == true
        },
    ) {
        content()
        typed?.takeIf { screen != null && live != null }?.let {
            LiveDialOverlay(it, { live?.now() ?: 0 }, Modifier.align(Alignment.BottomStart), overPage = true)
        }
        // After the screens' own: the key stops above, a gesture comes here.
        BackHandler(enabled = typed?.typing == true) { dial?.back() }
    }
}
