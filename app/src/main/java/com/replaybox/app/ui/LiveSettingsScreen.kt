package com.replaybox.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import kotlinx.coroutines.launch

/** Paramètres > Direct (DESIGN.md « Settings »): « vu » by hand or automatic, for the current Profile on this device. */
@Composable
fun LiveSettingsScreen() {
    val marks = ReplayboxApplication.liveMarks
    val saved by marks.state.collectAsState()
    val profile by ReplayboxApplication.profiles.currentProfile.collectAsState()
    val mobile = LocalMobile.current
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
            initialFocus = true,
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
    }
}
