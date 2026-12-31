package com.replaybox.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.replaybox.BuildConfig
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.app.update.UpdateState
import com.replaybox.core.health.CiHealth
import com.replaybox.core.health.Health
import com.replaybox.core.health.HealthState
import com.replaybox.core.health.LocalHealth

/** Survives the trip to a Provider page or « À propos »: Back lands on the row that opened it. */
class SettingsUiState {
    var lastGroupId: String? = null
}

/** Row key of « À propos » in [SettingsUiState.lastGroupId] (Provider rows use their group id). */
internal const val ABOUT_ROW = "about"

/** Row key of « Sous-titres ». */
internal const val SUBTITLES_ROW = "subtitles"
internal const val LIVE_ROW = "live"

/** Row key of « Profils ». */
internal const val PROFILES_ROW = "profiles"

/** Row key of « Synchronisation ». */
internal const val SYNC_ROW = "sync"

/**
 * Paramètres: « Sous-titres », « Direct », « Profils », « Synchronisation », one row per Provider with its
 * Santé badge and account summary (ROADMAP M3 « Paramètres par Provider »), then « À propos ». Ten rows
 * overflow the 540 dp canvas, so the list scrolls (focus brings each row into view). The CI file is
 * fetched in the background; the list composes at once from what is in memory.
 */
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onOpenSubtitles: () -> Unit,
    onOpenLive: () -> Unit,
    onOpenProfiles: () -> Unit,
    onOpenSync: () -> Unit,
    onOpenProvider: (String) -> Unit,
    onOpenAbout: () -> Unit,
) {
    val groups = ProviderGroups.all
    val ci = rememberCiHealth()
    val requesters = remember { (listOf(SUBTITLES_ROW, LIVE_ROW, PROFILES_ROW, SYNC_ROW) + groups.map { it.id } + ABOUT_ROW).associateWith { FocusRequester() } }
    val subtitles by ReplayboxApplication.subtitleStyle.style.collectAsState()
    val liveMarks by ReplayboxApplication.liveMarks.state.collectAsState()
    val update by ReplayboxApplication.updater.state.collectAsState()
    val profiles by ReplayboxApplication.profiles.profiles.collectAsState()
    val currentProfile by ReplayboxApplication.profiles.currentProfile.collectAsState()
    val sync by ReplayboxApplication.syncOrchestrator.state.collectAsState()
    val syncAvailable = rememberSyncAvailable()

    LaunchedEffect(Unit) {
        val target = state.lastGroupId?.takeIf { it in requesters } ?: SUBTITLES_ROW
        runCatching { requesters.getValue(target).requestFocus() }
    }

    SettingsColumn {
        ScreenTitle(stringResource(R.string.settings_title))
        Spacer(Modifier.size(TITLE_GAP))
        SettingsRow(
            title = stringResource(R.string.settings_subtitles),
            summary = stringResource(
                R.string.subtitle_summary,
                sizeLabel(subtitles.size),
                backgroundLabel(subtitles.background).lowercase(),
            ),
            requester = requesters.getValue(SUBTITLES_ROW),
            onClick = {
                state.lastGroupId = SUBTITLES_ROW
                onOpenSubtitles()
            },
        )
        SettingsRow(
            title = stringResource(R.string.live_title),
            summary = stringResource(if (currentProfile.id in liveMarks.automatic) R.string.live_mark_summary_automatic else R.string.live_mark_summary_by_hand),
            requester = requesters.getValue(LIVE_ROW),
            onClick = {
                state.lastGroupId = LIVE_ROW
                onOpenLive()
            },
        )
        SettingsRow(
            title = stringResource(R.string.settings_profiles),
            summary = stringResource(
                R.string.profile_summary,
                currentProfile.name,
                pluralStringResource(R.plurals.profile_count, profiles.size, profiles.size),
            ),
            requester = requesters.getValue(PROFILES_ROW),
            onClick = {
                state.lastGroupId = PROFILES_ROW
                onOpenProfiles()
            },
        )
        val syncSummary = syncSummary(sync, syncAvailable)
        SettingsRow(
            title = stringResource(R.string.settings_sync),
            // Empty while the account is read: the row keeps its height, nothing jumps.
            summary = syncSummary.text.orEmpty(),
            summaryColor = if (syncSummary.alert) Rb.error else Rb.textSecondary,
            requester = requesters.getValue(SYNC_ROW),
            onClick = {
                state.lastGroupId = SYNC_ROW
                onOpenSync()
            },
        )
        for (group in groups) {
            SettingsRow(
                title = group.name,
                summary = accountSummary(group),
                requester = requesters.getValue(group.id),
                onClick = {
                    state.lastGroupId = group.id
                    onOpenProvider(group.id)
                },
            ) {
                HealthBadge(groupState(ci[group.id], ReplayboxApplication.localHealth.read(group.id, Providers.unlistedPages())))
            }
        }
        val ready = update as? UpdateState.Ready
        SettingsRow(
            title = stringResource(R.string.settings_about),
            summary = if (ready != null) {
                stringResource(R.string.about_version_update, BuildConfig.VERSION_NAME, ready.version.toString())
            } else {
                stringResource(R.string.about_version, BuildConfig.VERSION_NAME)
            },
            requester = requesters.getValue(ABOUT_ROW),
            onClick = {
                state.lastGroupId = ABOUT_ROW
                onOpenAbout()
            },
        )
    }
}

/**
 * The scrolling column of a Paramètres list page (Paramètres, Profils): the title at 104 dp, rows
 * 12 dp apart. It scrolls on the box too; each row carries half the gap above and below it inside
 * its focus target, so a row brought into view keeps its ring clear of the edge.
 */
@Composable
internal fun SettingsColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = Rb.contentStart,
                top = Rb.safeTop + 8.dp,
                end = Rb.safeHorizontal,
                bottom = Rb.safeBottom - ROW_GAP / 2,
            ),
        content = content,
    )
}

/**
 * A Paramètres row: optional [leading] (a Profil avatar, given the row's focus), the title, an
 * optional summary line, optional trailing status (the Santé badge).
 */
@Composable
internal fun SettingsRow(
    title: String,
    summary: String?,
    requester: FocusRequester,
    onClick: () -> Unit,
    onFocused: () -> Unit = {},
    summaryColor: Color = Rb.textSecondary,
    leading: (@Composable (focused: Boolean) -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .focusRequester(requester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .tvClickable(onClick)
            .padding(vertical = ROW_GAP / 2)
            .textWidth(ROW_WIDTH)
            .focusRing(focused, ROW_RADIUS)
            .background(if (focused) Rb.surfaceRaised else Rb.surface, Rb.cardShape)
            .padding(horizontal = if (isPortraitLayout) 16.dp else 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.let {
            it(focused)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = RbType.railTitle, color = Rb.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            summary?.let {
                Text(
                    text = it,
                    style = RbType.meta,
                    color = summaryColor,
                    maxLines = if (isPortraitLayout) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.let {
            Spacer(Modifier.width(16.dp))
            it()
        }
    }
}

/** « Connecté : … », « Non connecté » or « Sans compte ». */
@Composable
internal fun accountSummary(group: ProviderGroup): String {
    val account = group.account ?: return stringResource(R.string.account_none)
    val email = account.storedEmail()
    return if (email != null) stringResource(R.string.account_signed_in, email) else stringResource(R.string.account_signed_out)
}

/** Dot plus label, never colour alone: filled white (OK), filled coral (KO), hollow Mist ring (unknown). */
@Composable
internal fun HealthBadge(state: HealthState) {
    val (label, color) = when (state) {
        HealthState.OK -> R.string.health_ok to Rb.text
        HealthState.KO -> R.string.health_ko to Rb.error
        HealthState.UNKNOWN -> R.string.health_unknown to Rb.textSecondary
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(12.dp)
                .then(
                    if (state == HealthState.UNKNOWN) {
                        Modifier.border(2.dp, color, CircleShape)
                    } else {
                        Modifier.background(color, CircleShape)
                    },
                ),
        )
        Spacer(Modifier.width(8.dp))
        Text(stringResource(label), style = RbType.bodyStrong, color = color, maxLines = 1)
    }
}

internal fun groupState(ci: CiHealth?, local: LocalHealth): HealthState =
    Health.combine(Health.ciState(ci), Health.localState(local))

/**
 * CI Santé for every group: what is in memory now (unknown on a cold start
 * or offline), then the fetched file. The fetch never blocks the first frame.
 */
@Composable
internal fun rememberCiHealth(): Map<String, CiHealth> {
    val source = ReplayboxApplication.ciHealth
    var health by remember { mutableStateOf(source.cached()) }
    LaunchedEffect(Unit) { health = source.health() }
    return health
}

/** Paramètres rows and the Profils note. */
internal val ROW_WIDTH = 600.dp

/** Space between two rows; five 72 dp rows and the title fill the 540 dp canvas, a sixth scrolls. */
internal val ROW_GAP = 12.dp

/** Title to the first row plate: 28 dp as before the scroll, half a row gap of it inside the row's focus target. */
internal val TITLE_GAP = 28.dp - ROW_GAP / 2

/** Matches Rb.cardShape so the ring stays concentric with the row. */
private val ROW_RADIUS = 10.dp
