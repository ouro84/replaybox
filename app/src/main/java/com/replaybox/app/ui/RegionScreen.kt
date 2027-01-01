package com.replaybox.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.provider.francetv.FtvRegions

/** Paramètres > Direct > « Ma région » (DESIGN.md « Settings »), for the current Profile. OK saves, then [onDone]. */
@Composable
fun RegionScreen(onDone: () -> Unit) {
    val regions = ReplayboxApplication.profileRegions
    val choice by regions.choice.collectAsState()
    AntennaChoices(
        title = stringResource(R.string.region_title),
        hint = stringResource(R.string.region_hint),
        none = stringResource(R.string.region_none),
        antennas = FtvRegions.FRANCE_3,
        selected = FtvRegions.region(choice),
        onSelect = { antenna ->
            regions.update { it.copy(region = antenna?.id?.value) }
            onDone()
        },
    )
}

/** Paramètres > Direct > « Mon territoire »: as [RegionScreen], for La 1ère. */
@Composable
fun TerritoryScreen(onDone: () -> Unit) {
    val regions = ReplayboxApplication.profileRegions
    val choice by regions.choice.collectAsState()
    AntennaChoices(
        title = stringResource(R.string.territory_title),
        hint = stringResource(R.string.territory_hint),
        none = stringResource(R.string.territory_none),
        antennas = FtvRegions.LA_1ERE,
        selected = FtvRegions.territory(choice),
        onSelect = { antenna ->
            regions.update { it.copy(territory = antenna?.id?.value) }
            onDone()
        },
    )
}

/**
 * [none] then the short names, read from left to right; the saved one has a check and the initial
 * focus. Three columns, one in portrait.
 */
@Composable
internal fun AntennaChoices(
    title: String,
    hint: String,
    none: String,
    antennas: List<FtvRegions.Antenna>,
    selected: FtvRegions.Antenna?,
    onSelect: (FtvRegions.Antenna?) -> Unit,
) {
    val initial = remember { FocusRequester() }
    // Not keyed on the choice: a Sync that changes it does not move the focus.
    val first = remember { selected }
    LaunchedEffect(Unit) { runCatching { initial.requestFocus() } }
    val portrait = isPortraitLayout
    SettingsColumn {
        ScreenTitle(title)
        Spacer(Modifier.size(12.dp))
        Text(hint, style = RbType.body, color = Rb.textSecondary, modifier = Modifier.textWidth(720.dp))
        Spacer(Modifier.size(20.dp))
        Column(
            // The page's own bottom margin leaves half a gap to its last row.
            modifier = Modifier.padding(bottom = ROW_GAP / 2).keepsSafeMargins(),
            verticalArrangement = Arrangement.spacedBy(if (portrait) 8.dp else GRID_GAP),
        ) {
            for (row in (listOf<FtvRegions.Antenna?>(null) + antennas).chunked(if (portrait) 1 else GRID_COLUMNS)) {
                Row(Modifier.widthIn(max = GRID_WIDTH), horizontalArrangement = Arrangement.spacedBy(GRID_GAP)) {
                    for (antenna in row) {
                        key(antenna?.id) {
                            val own = remember { FocusRequester() }
                            PanelButton(
                                label = antenna?.label?.name ?: none,
                                icon = if (antenna == selected) Icons.Filled.Check else null,
                                requester = if (antenna == first) initial else own,
                                modifier = Modifier.weight(1f),
                                inset = if (portrait) 12.dp else 16.dp,
                                onClick = { onSelect(antenna) },
                            )
                        }
                    }
                    // The last row keeps the columns of the others.
                    if (!portrait) repeat(GRID_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** What is brought into view inside keeps the safe margins above and below it (The Overscan Rule). */
@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.keepsSafeMargins(): Modifier = composed {
    val above = with(LocalDensity.current) { Rb.safeTop.toPx() }
    val below = with(LocalDensity.current) { Rb.safeBottom.toPx() }
    val responder = remember(above, below) {
        object : BringIntoViewResponder {
            override fun calculateRectForParent(localRect: Rect): Rect =
                Rect(localRect.left, localRect.top - above, localRect.right, localRect.bottom + below)

            // The page scrolls, not the grid.
            override suspend fun bringChildIntoView(localRect: () -> Rect?) = Unit
        }
    }
    bringIntoViewResponder(responder)
}

private const val GRID_COLUMNS = 3
private val GRID_GAP = 12.dp

/** What the margins of the box leave; a wider tablet does not stretch the buttons. */
private val GRID_WIDTH = 808.dp
