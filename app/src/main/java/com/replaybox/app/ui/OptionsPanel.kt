package com.replaybox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.replaybox.R

/** One choice in a row; [selected] is drawn as a check, never by color alone. */
internal data class OptionChip(
    val label: String,
    val selected: Boolean,
    /** Stays when the label changes once pressed: the focus stays too. */
    val id: String = label,
    val onSelect: () -> Unit,
)

/** [note] is a line under the chips. */
internal data class OptionRow(val title: String, val chips: List<OptionChip>, val note: String? = null)

/**
 * Options panel (decision Q2): Audio, Sous-titres, Qualité, Vitesse, each a
 * row of chips built from the tracks the player has (Q10). It takes the
 * controls' place at the bottom, over the same scrim; Up/Down change rows,
 * Left/Right change choices, OK selects, Back or MENU close.
 */
@Composable
internal fun OptionsPanel(rows: List<OptionRow>, modifier: Modifier = Modifier, rowsModifier: Modifier = Modifier) {
    val initial = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { initial.requestFocus() }
    }
    // A row or a chip that goes with its programme takes the focus along: the first row left takes it back.
    var hasFocus by remember { mutableStateOf(false) }
    val shown = rows.map { row -> row.title to row.chips.map { it.id } }
    LaunchedEffect(shown) {
        withFrameNanos { }
        withFrameNanos { }
        if (!hasFocus) runCatching { initial.requestFocus() }
    }
    Column(
        modifier
            .onFocusChanged { hasFocus = it.hasFocus }
            .fillMaxWidth()
            .background(Brush.verticalGradient(0f to Color.Transparent, 0.2f to Rb.ground.copy(alpha = 0.8f), 1f to Rb.ground.copy(alpha = 0.94f)))
            .padding(start = Rb.safeHorizontal, end = Rb.safeHorizontal, top = 72.dp, bottom = Rb.safeBottom),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(stringResource(R.string.options_title), style = RbType.railTitle, color = Rb.text)
        // Same 14 dp rhythm as the outer column: the layout is unchanged by this wrapper.
        Column(rowsModifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        rows.forEachIndexed { rowIndex, row ->
            // The whole row: one that comes or goes above leaves the others, and their focus, alone.
            key(row.title) {
            Row {
                Box(Modifier.textWidth(180.dp).height(BUTTON_HEIGHT), contentAlignment = Alignment.CenterStart) {
                    Text(row.title, style = RbType.bodyStrong, color = Rb.textSecondary)
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.mobileHorizontalScroll(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val focusIndex = if (rowIndex == 0) row.chips.indexOfFirst { it.selected }.coerceAtLeast(0) else -1
                    row.chips.forEachIndexed { index, chip ->
                        key(chip.id) {
                            PanelButton(
                                label = chip.label,
                                icon = if (chip.selected) Icons.Filled.Check else null,
                                requester = if (index == focusIndex) initial else remember { FocusRequester() },
                                onClick = chip.onSelect,
                            )
                        }
                    }
                }
                row.note?.let { Text(it, style = RbType.meta, color = Rb.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
            }
        }
        }
    }
}

/** Of a PanelButton outside portrait: the titles centre on the chips, not on the note under them. */
private val BUTTON_HEIGHT = 44.dp
