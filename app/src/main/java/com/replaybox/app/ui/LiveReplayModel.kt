package com.replaybox.app.ui

import com.replaybox.core.data.CatalogStore
import com.replaybox.core.data.LiveMarks
import com.replaybox.core.data.LiveMatch
import com.replaybox.core.data.LiveMatcher
import com.replaybox.core.data.LiveWatchTime
import com.replaybox.core.data.isFor
import com.replaybox.core.model.Episode
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** « Vu » for the Épisode on screen. [NONE]: it is not known for certain, or not yet. */
internal enum class LiveSeen { NONE, UNWATCHED, WAITING, WATCHED }

/** What the viewer can do with the programme on screen, once it is matched with the replay. */
internal data class LiveOffer(val showTitle: String, val episodeTitle: String?, val pinned: Boolean, val seen: LiveSeen) {
    /** « Un si grand soleil · Épisode du mardi 29 décembre 2026 »: what the buttons act on. */
    val target: String
        get() = listOfNotNull(showTitle, episodeTitle?.takeIf { it.isNotBlank() && it != showTitle }).joinToString(" · ")
}

/**
 * Favoris and « vu » in the Direct (issue #110). [onScreen] follows the programme the viewer sees, late
 * or not; [offer] is null while nothing certain is known of it. Main thread; what the viewer asks for is
 * written on [writes], so that leaving the player loses nothing.
 */
internal class LiveReplayModel(
    private val matcher: LiveMatcher,
    private val catalog: CatalogStore,
    private val marks: LiveMarks,
    private val time: LiveWatchTime,
    private val profile: () -> String,
    private val scope: CoroutineScope,
    private val writes: CoroutineScope,
) {
    /** The answer of the Programme's page; [episode] is null when the replay does not have it yet. */
    private class Looked(val episode: Episode?)

    private val shown = MutableStateFlow<LiveOffer?>(null)
    val offer: StateFlow<LiveOffer?> = shown.asStateFlow()

    private var channel: LiveChannelId? = null
    private var programme: LiveProgramme? = null
    private var match: LiveMatch? = null
    private var looked: Looked? = null
    private var following: Job? = null
    private val pinning = Mutex()

    /** To call as often as wanted: only a change asks anything. */
    fun onScreen(channel: LiveChannelId?, programme: LiveProgramme?) {
        val before = this.programme
        val same = channel == this.channel && (programme?.startAt == before?.startAt || sameEpisode(programme, before))
        if (same && programme?.replay == before?.replay) {
            // The guide may correct the times.
            this.programme = programme
            return
        }
        this.channel = channel
        this.programme = programme
        following?.cancel()
        if (!same) forget()
        if (channel == null || programme == null) return
        following = scope.launch { follow(channel, programme) }
    }

    private fun sameEpisode(one: LiveProgramme?, other: LiveProgramme?): Boolean =
        one?.replay?.episode.let { it != null && it == other?.replay?.episode }

    private fun forget() {
        match = null
        looked = null
        shown.value = null
    }

    private suspend fun follow(channel: LiveChannelId, programme: LiveProgramme) {
        // Null too when the network failed: asked again while the programme is on. What the
        // broadcasters are asked stays rare, each source keeps its answers.
        var match = matcher.match(channel, programme)
        while (match == null) {
            forget()
            delay(ASK_AGAIN_MS)
            match = matcher.match(channel, programme)
        }
        publish(match, programme)
    }

    private suspend fun publish(match: LiveMatch, programme: LiveProgramme) {
        // The Programme alone while its page is read: « Favoris » does not wait for it.
        // Nor does « vu » go away when the guide only completes this programme.
        val page = MutableStateFlow(looked)
        coroutineScope {
            launch {
                val airing = match.airing
                if (airing == null) page.value = Looked(null)
                while (airing != null) {
                    page.value = Looked(matcher.episode(airing, LiveMarks.READ_EVERY_MS))
                    if (page.value?.episode != null) break
                    delay(ASK_AGAIN_MS)
                }
            }
            combine(page, catalog.updates, marks.state) { found, _, _ -> found }.collect { found ->
                this@LiveReplayModel.match = match
                looked = found
                shown.value = LiveOffer(
                    showTitle = match.showTitle,
                    episodeTitle = found?.episode?.title ?: programme.subtitle,
                    pinned = catalog.isFavorite(match.show),
                    seen = if (found == null) LiveSeen.NONE else seen(match, found.episode),
                )
            }
        }
    }

    private suspend fun seen(match: LiveMatch, episode: Episode?): LiveSeen {
        val airing = match.airing ?: return LiveSeen.NONE
        val id = profile()
        return when {
            episode != null && catalog.finishedAt(listOf(episode.id.value), setOf(id)).isNotEmpty() -> LiveSeen.WATCHED
            marks.state.value.waiting.any { it.isFor(id, airing) } -> LiveSeen.WAITING
            else -> LiveSeen.UNWATCHED
        }
    }

    /** « Ajouter aux Favoris » / « Retirer des Favoris ». */
    fun togglePin() {
        val show = match?.show ?: return
        // One after the other: two quick presses cancel out.
        writes.launch { pinning.withLock { catalog.toggleFavorite(show) } }
    }

    /** « Marquer comme vu », « Annuler le marquage » or « Marquer comme non vu ». */
    fun toggleSeen() {
        val airing = match?.airing ?: return
        val on = programme ?: return
        val id = profile()
        // The viewer decided: the automatic setting leaves this programme alone.
        channel?.let { time.decided(id, it, on, airing.episode) }
        when (shown.value?.seen) {
            LiveSeen.UNWATCHED -> mark(id, on)
            LiveSeen.WAITING -> writes.launch { marks.cancel(id, airing) }
            LiveSeen.WATCHED -> looked?.episode?.let { writes.launch { catalog.markUnwatched(it.id) } }
            LiveSeen.NONE, null -> Unit
        }
    }

    /** The image went from [fromMs] to [toMs], the stream's own time, while playing in sight. */
    fun watched(fromMs: Long, toMs: Long) {
        val channel = channel ?: return
        val id = profile()
        // Even without a programme: the guide often names it some minutes after it began.
        time.watched(id, channel, fromMs, toMs)
        val on = programme ?: return
        if (id !in marks.state.value.automatic || shown.value?.seen != LiveSeen.UNWATCHED) return
        if (time.ratio(id, channel, on) < LiveWatchTime.WATCHED_RATIO) return
        if (time.decided(id, channel, on, match?.airing?.episode)) mark(id, on)
    }

    private fun mark(profile: String, on: LiveProgramme) {
        val match = match ?: return
        val episode = looked?.episode
        writes.launch { marks.mark(profile, match, episode, on.endAt) }
    }

    companion object {
        /** Without a match, or without its Épisode, before the next try. */
        const val ASK_AGAIN_MS = 120_000L
    }
}
