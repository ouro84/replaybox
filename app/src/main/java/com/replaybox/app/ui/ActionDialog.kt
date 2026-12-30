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
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.replaybox.R

/** One button of an [ActionDialog]; « Annuler » is added by the dialog itself. */
internal data class DialogAction(val label: String, val onClick: () -> Unit)

/**
 * Options dialog of an Épisode (DESIGN.md « Options dialogs »): a Slate Surface
 * panel that hugs its content up to 440 dp, the title in Rail Title, an optional
 * Body Mist hint, then panel buttons 24 dp below with « Annuler » first and focused.
 * One action sits in a row next to « Annuler » when both labels fit whole; else, and with more
 * actions, they stack, as wide as the widest. In portrait they always stack, as wide as the panel.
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
    val cancelLabel = stringResource(R.string.cancel)
    val panelWidth = PANEL_WIDTH * LocalTextRatio.current
    val measurer = rememberTextMeasurer()
    val labelStyle = RbType.bodyStrong
    val stacked = portrait || actions.size > 1 || !fitsOneRow(
        labels = (listOf(cancelLabel) + actions.map { it.label }).map { label ->
            with(density) { measurer.measure(label, labelStyle, maxLines = 1, density = density).size.width.toDp() }
        },
        panel = panelWidth,
    )
    Dialog(onDismissRequest = onDismiss) { CompositionLocalProvider(LocalDensity provides density) {
        Column(
            Modifier
                // Hug the content (« Quitter Replaybox ? » is short) but never pass 440 dp,
                // where a long title wraps to its second line.
                .widthIn(max = panelWidth)
                .then(if (portrait) Modifier.fillMaxWidth() else Modifier.width(IntrinsicSize.Max))
                // Opened by holding OK: what is left of that press is not for « Annuler ».
                .onPreviewKeyEvent { event ->
                    val key = event.nativeKeyEvent
                    isOkKey(key.keyCode) && !ok.takes(down = event.type == KeyEventType.KeyDown, repeatCount = key.repeatCount)
                }
                .background(Rb.surface, Rb.cardShape)
                .padding(PANEL_PADDING),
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
            val buttonModifier = if (stacked) Modifier.fillMaxWidth() else Modifier
            val buttons: @Composable () -> Unit = {
                PanelButton(
                    cancelLabel,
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
                Column(Modifier.padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(BUTTON_GAP)) { buttons() }
            } else {
                Row(Modifier.padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(BUTTON_GAP)) { buttons() }
            }
        }
    } }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { cancel.requestFocus() }
    }
}

private val PANEL_WIDTH = 440.dp
private val PANEL_PADDING = 24.dp
private val BUTTON_GAP = 12.dp

/** The padding of a [PanelButton] on each side of its label, outside portrait. */
private val BUTTON_INSET = 20.dp

/** Whether buttons with [labels] of these widths sit side by side in a [panel] this wide, none cut. */
internal fun fitsOneRow(labels: List<Dp>, panel: Dp): Boolean {
    val buttons = labels.fold(0.dp) { width, label -> width + label + BUTTON_INSET * 2 }
    return buttons + BUTTON_GAP * (labels.size - 1) + PANEL_PADDING * 2 <= panel
}
