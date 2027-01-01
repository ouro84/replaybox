package com.replaybox.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.provider.francetv.FtvRegions
import kotlinx.coroutines.launch

/** What survives leaving Paramètres > Direct for a page of its own. */
class LiveSettingsUiState {
    /** The row whose page the viewer comes back from: it gets the focus. */
    internal var opened: LocalRow? = null
}

internal enum class LocalRow { REGION, TERRITORY }

/**
 * Paramètres > Direct (DESIGN.md « Settings »): « vu » by hand or automatic, for the current Profile on
 * this device, then « Ma région » and « Mon territoire », which follow the Profile through the Synchro.
 */
@Composable
fun LiveSettingsScreen(state: LiveSettingsUiState, onOpenRegion: () -> Unit, onOpenTerritory: () -> Unit) {
    val marks = ReplayboxApplication.liveMarks
    val saved by marks.state.collectAsState()
    val profile by ReplayboxApplication.profiles.currentProfile.collectAsState()
    val choice by ReplayboxApplication.profileRegions.choice.collectAsState()
    val mobile = LocalMobile.current
    val rows = remember { LocalRow.values().associateWith { FocusRequester() } }
    val backFrom = remember { state.opened.also { state.opened = null } }
    if (backFrom != null) LaunchedEffect(Unit) { runCatching { rows.getValue(backFrom).requestFocus() } }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .mobileVerticalScroll()
            .padding(start = Rb.contentStart, top = Rb.safeTop + 8.dp, end = Rb.safeHorizontal),
    ) {
        ScreenTitle(stringResource(R.string.live_title))
        Spacer(Modifier.size(16.dp))
        ChoiceRow(
            title = stringResource(R.string.mark_watched),
            choices = listOf(false, true),
            selected = profile.id in saved.automatic,
            label = { stringResource(if (it) R.string.live_mark_automatic else R.string.live_mark_by_hand) },
            initialFocus = backFrom == null,
            onSelect = { on -> ReplayboxApplication.appScope.launch { marks.setAutomatic(profile.id, on) } },
        )
        Spacer(Modifier.size(20.dp))
        val lines = listOfNotNull(
            stringResource(if (mobile) R.string.live_mark_hint_mobile else R.string.live_mark_hint),
            stringResource(R.string.live_mark_download_hint).takeIf { mobile },
            stringResource(R.string.live_mark_scope, profile.name),
        )
        for (line in lines) {
            Text(line, style = RbType.body, color = Rb.textSecondary, modifier = Modifier.textWidth(720.dp).padding(bottom = 8.dp))
        }
        Spacer(Modifier.size(20.dp - ROW_GAP / 2))
        SettingsRow(
            title = stringResource(R.string.region_title),
            summary = FtvRegions.region(choice)?.name ?: stringResource(R.string.region_none),
            requester = rows.getValue(LocalRow.REGION),
            onClick = {
                state.opened = LocalRow.REGION
                onOpenRegion()
            },
        )
        SettingsRow(
            title = stringResource(R.string.territory_title),
            summary = FtvRegions.territory(choice)?.name ?: stringResource(R.string.territory_none),
            requester = rows.getValue(LocalRow.TERRITORY),
            onClick = {
                state.opened = LocalRow.TERRITORY
                onOpenTerritory()
            },
        )
        Spacer(Modifier.size(12.dp - ROW_GAP / 2))
        Text(stringResource(R.string.local_scope, profile.name), style = RbType.body, color = Rb.textSecondary, modifier = Modifier.textWidth(720.dp))
    }
}
