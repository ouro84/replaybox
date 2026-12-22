package com.replaybox.app.ui

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.Period
import androidx.media3.exoplayer.dash.manifest.ProgramInformation
import androidx.media3.exoplayer.dash.manifest.ServiceDescriptionElement
import androidx.media3.exoplayer.dash.manifest.UtcTimingElement
import java.time.Instant

/**
 * A live manifest without `UTCTiming` (France TV, LCI) makes Media3 ask an NTP server before it plays:
 * seconds lost at each zap where UDP 123 is blocked. [now], already corrected by the servers' `Date`,
 * is put in its place. A manifest that gives its own time is left as it is.
 */
@OptIn(UnstableApi::class)
internal class LiveDashManifestParser(private val now: () -> Long) : DashManifestParser() {

    override fun buildMediaPresentationDescription(
        availabilityStartTime: Long,
        durationMs: Long,
        minBufferTimeMs: Long,
        dynamic: Boolean,
        minUpdateTimeMs: Long,
        timeShiftBufferDepthMs: Long,
        suggestedPresentationDelayMs: Long,
        publishTimeMs: Long,
        programInformation: ProgramInformation?,
        utcTiming: UtcTimingElement?,
        serviceDescription: ServiceDescriptionElement?,
        location: Uri?,
        periods: List<Period>,
    ): DashManifest = super.buildMediaPresentationDescription(
        availabilityStartTime,
        durationMs,
        minBufferTimeMs,
        dynamic,
        minUpdateTimeMs,
        timeShiftBufferDepthMs,
        suggestedPresentationDelayMs,
        publishTimeMs,
        programInformation,
        utcTiming ?: if (dynamic) UtcTimingElement(DIRECT, Instant.ofEpochMilli(now()).toString()) else null,
        serviceDescription,
        location,
        periods,
    )

    private companion object {
        /** The time itself, in the manifest: nothing to ask. */
        const val DIRECT = "urn:mpeg:dash:utc:direct:2014"
    }
}
