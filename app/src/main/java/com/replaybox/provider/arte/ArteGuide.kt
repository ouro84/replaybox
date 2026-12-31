package com.replaybox.provider.arte

import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.LiveReplay
import com.replaybox.provider.api.BackgroundWork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Arte's TV guide (SPEC « Du Direct au replay »): the Direct of Arte comes from France TV, which does
 * not know Arte's ids. Read only when somebody watches Arte in Direct, once per day of broadcasts
 * and under the [ArteBudget]; a day that failed is left alone for an hour.
 */
class ArteGuide(private val http: ArteHttp, private val clock: () -> Long = System::currentTimeMillis) {

    private class Day(val slots: List<ArteSlot>?, val readAt: Long)

    /** The last two days asked: late at night, or after midnight, the viewer may still be in the first. */
    private val days = LinkedHashMap<LocalDate, Day>()
    private val lock = Mutex()

    /** The programme Arte broadcasts from [startAt], to the minute; null when the guide does not tell. */
    suspend fun replayAt(startAt: Long): LiveReplay? {
        val start = Instant.ofEpochMilli(startAt)
        val minute = start.truncatedTo(ChronoUnit.MINUTES)
        val slot = day(dayOf(start)).orEmpty().singleOrNull { it.startAt.truncatedTo(ChronoUnit.MINUTES) == minute } ?: return null
        return LiveReplay(ArteParsers.showId(slot.programId), EpisodeId(ArteParsers.ID_PREFIX + slot.programId), slot.hasReplay)
    }

    private suspend fun day(day: LocalDate): List<ArteSlot>? = lock.withLock {
        days[day]?.takeIf { it.slots != null || clock() - it.readAt in 0 until ArteBudget.FAILED_MS }?.let { return it.slots }
        val slots = try {
            withContext(Dispatchers.IO + BackgroundWork) { http.guide(day) }
        } catch (_: ArteUnreachableException) {
            // No network: nothing was asked, the next call may try again.
            return null
        } catch (_: IOException) {
            null
        }
        days.remove(day)
        days[day] = Day(slots, clock())
        if (days.size > MAX_DAYS) days.remove(days.keys.first())
        slots
    }

    private companion object {
        const val MAX_DAYS = 2
        val PARIS: ZoneId = ZoneId.of("Europe/Paris")
        val DAY_STARTS: Duration = Duration.ofHours(5)

        fun dayOf(start: Instant): LocalDate = start.atZone(PARIS).toLocalDateTime().minus(DAY_STARTS).toLocalDate()
    }
}
