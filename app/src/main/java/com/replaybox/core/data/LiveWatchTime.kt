package com.replaybox.core.data

import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.LiveChannelId
import com.replaybox.core.model.LiveProgramme

/**
 * How much of each programme each Profile really watched in Direct, kept while the app lives and never
 * written. By the time of the stream on screen: a pause adds nothing, a passage seen twice counts
 * once, and the pieces before and after a zap add up. Kept by Chaîne, not by programme: a guide that
 * moves the times of what is on air loses nothing. Main thread.
 */
class LiveWatchTime {
    /** Sorted, apart from each other. */
    private val seen = HashMap<Pair<String, LiveChannelId>, List<LongRange>>()

    /** The image went from [fromMs] to [toMs], both the stream's own time (epoch ms), while playing. */
    fun watched(profile: String, channel: LiveChannelId, fromMs: Long, toMs: Long) {
        // A longer step is a jump (+10 s, « Revenir au direct »), a negative one goes back.
        if (toMs - fromMs !in 1..LONGEST_STEP_MS) return
        seen.merge(profile to channel, listOf(fromMs..toMs)) { before, piece -> join(before + piece) }
    }

    /** One programme, by its [startAt] or by its [episode]: the guide may move the first. */
    private data class Decided(val profile: String, val channel: LiveChannelId, val startAt: Long?, val episode: EpisodeId?)

    private val decided = HashSet<Decided>()

    /** « Vu » was settled for this programme, by the viewer or the automatic setting. False when it already was. */
    fun decided(profile: String, channel: LiveChannelId, programme: LiveProgramme, episode: EpisodeId?): Boolean {
        val byStart = decided.add(Decided(profile, channel, programme.startAt, null))
        val byEpisode = episode == null || decided.add(Decided(profile, channel, null, episode))
        return byStart && byEpisode
    }

    /** Share of [programme] this Profile watched, 0 to 1. */
    fun ratio(profile: String, channel: LiveChannelId, programme: LiveProgramme): Double {
        val length = programme.endAt - programme.startAt
        if (length <= 0) return 0.0
        val watched = seen[profile to channel].orEmpty()
            .sumOf { (minOf(it.last, programme.endAt) - maxOf(it.first, programme.startAt)).coerceAtLeast(0) }
        return (watched.toDouble() / length).coerceIn(0.0, 1.0)
    }

    private fun join(pieces: List<LongRange>): List<LongRange> {
        val joined = ArrayList<LongRange>()
        for (piece in pieces.sortedBy { it.first }) {
            val last = joined.lastOrNull()
            if (last != null && piece.first <= last.last) {
                joined[joined.lastIndex] = last.first..maxOf(last.last, piece.last)
            } else {
                joined += piece
            }
        }
        return joined
    }

    companion object {
        /** From this share on, the automatic setting marks the Épisode as watched. */
        const val WATCHED_RATIO = 0.8

        /** Between two readings of the position; under the 10 s of a step of the remote. */
        const val LONGEST_STEP_MS = 5_000L
    }
}
