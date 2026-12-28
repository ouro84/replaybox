package com.replaybox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.replaybox.R

/** One button of an [ActionDialog]; « Annuler » is added by the dialog itself. */
internal data class DialogAction(val label: String, val onClick: () -> Unit)

/**
 * Options dialog of an Épisode (DESIGN.md « Options dialogs »): a Slate Surface
 * panel that hugs its content up to 440 dp, the title in Rail Title, an optional
 * Body Mist hint, then panel buttons 24 dp below with « Annuler » first and focused.
 * One action sits in a row next to « Annuler »; more stack, as wide as the widest. In portrait they
 * always stack, as wide as the panel.
 */
@Composable
internal fun ActionDialog(
    title: String,
    hint: String?,
    actions: List<DialogAction>,
    onDismiss: () -> Unit,
    hintLines: Int = 2,
) {
    val cancel = remember { FocusRequester() }
    // A Dialog composes in its own window, which re-provides the system density: hand it the
    // screens' density so the compact canvas applies here too (same value on the box).
    val density = LocalDensity.current
    val portrait = isPortraitLayout
    val ok = remember { FreshOk() }
    Dialog(onDismissRequest = onDismiss) { CompositionLocalProvider(LocalDensity provides density) {
        Column(
            Modifier
                // Hug the content (« Quitter Replaybox ? » is short) but never pass 440 dp,
                // where a long title wraps to its second line.
                .widthIn(max = 440.dp * LocalTextRatio.current)
                .then(if (portrait) Modifier.fillMaxWidth() else Modifier.width(IntrinsicSize.Max))
                // Opened by holding OK: what is left of that press is not for « Annuler ».
                .onPreviewKeyEvent { event ->
                    val key = event.nativeKeyEvent
                    isOkKey(key.keyCode) && !ok.takes(down = event.type == KeyEventType.KeyDown, repeatCount = key.repeatCount)
                }
                .background(Rb.surface, Rb.cardShape)
                .padding(24.dp),
        ) {
            Text(title, style = RbType.railTitle, color = Rb.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            hint?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = RbType.body,
                    color = Rb.textSecondary,
                    maxLines = hintLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            val stacked = actions.size > 1 || portrait
            val buttonModifier = if (stacked) Modifier.fillMaxWidth() else Modifier
            val buttons: @Composable () -> Unit = {
                PanelButton(
                    stringResource(R.string.cancel),
                    icon = null,
                    requester = cancel,
                    modifier = buttonModifier,
                    onClick = onDismiss,
                )
                actions.forEachIndexed { index, action ->
                    key(index) {
                        PanelButton(
                            action.label,
                            icon = null,
                            requester = remember { FocusRequester() },
                            modifier = buttonModifier,
                            onClick = action.onClick,
                        )
                    }
                }
            }
            if (stacked) {
                Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { buttons() }
            } else {
                Row(Modifier.padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { buttons() }
            }
        }
    } }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { cancel.requestFocus() }
    }
}
