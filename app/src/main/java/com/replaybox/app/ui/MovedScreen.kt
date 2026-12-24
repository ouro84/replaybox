package com.replaybox.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.replaybox.R

/**
 * com.replaybox once the new package is installed (SPEC « Transfert local », DESIGN.md « Moved
 * screen »): the whole app gives way to this screen, laid out like « Qui regarde ? ». « Ouvrir la
 * nouvelle Replaybox » (initial focus) opens the new package, « Désinstaller celle-ci » asks the
 * system to uninstall this one; Back leaves. [onUninstall] returns false when no system screen
 * took the request: a Mist line then says where to uninstall.
 */
@Composable
fun MovedScreen(onOpen: () -> Unit, onUninstall: () -> Boolean, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val open = remember { FocusRequester() }
    val uninstall = remember { FocusRequester() }
    var uninstallRefused by remember { mutableStateOf(false) }
    val stay: () -> Boolean = { true }
    Box(Modifier.fillMaxSize().background(Rb.ground), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(start = Rb.safeHorizontal, end = Rb.safeHorizontal, top = Rb.safeTop, bottom = Rb.safeBottom),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.moved_title), style = RbType.display, color = Rb.text, textAlign = TextAlign.Center)
            Text(
                stringResource(if (uninstallRefused) R.string.moved_uninstall_elsewhere else R.string.moved_body),
                style = RbType.body,
                color = Rb.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 14.dp).widthIn(max = 720.dp),
            )
            val portrait = isPortraitLayout
            ButtonRow(Modifier.padding(top = 28.dp)) { cell ->
                PanelButton(
                    label = stringResource(R.string.moved_open),
                    icon = null,
                    requester = open,
                    modifier = cell.dpad(left = stay, up = stay, down = if (portrait) null else stay),
                    onClick = onOpen,
                )
                PanelButton(
                    label = stringResource(R.string.moved_uninstall),
                    icon = null,
                    requester = uninstall,
                    modifier = cell.dpad(right = stay, up = if (portrait) null else stay, down = stay),
                    onClick = { uninstallRefused = !onUninstall() },
                )
            }
        }
    }
    // Again when a D-pad key ends touch mode (mobile): a request made in touch mode focuses nothing.
    val inputMode = LocalInputModeManager.current.inputMode
    LaunchedEffect(inputMode) {
        withFrameNanos { }
        runCatching { open.requestFocus() }
    }
}
