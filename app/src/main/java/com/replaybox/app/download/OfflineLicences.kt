package com.replaybox.app.download

import android.media.MediaDrm
import android.os.Build
import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.drm.DrmSessionEventListener
import androidx.media3.exoplayer.drm.OfflineLicenseHelper
import com.replaybox.app.ui.widevineSessions
import com.replaybox.core.model.Stream

/** A licence the device keeps: [keys] is Android's name for it, base64; [endsAt] epoch ms, null without an end. */
internal data class KeptLicence(val keys: String, val endsAt: Long?)

/** The persistent Widevine licences of TF1+ and M6+, as their own servers lend them. */
@OptIn(UnstableApi::class)
internal class OfflineLicences(private val now: () -> Long = System::currentTimeMillis) {

    /** Asks the Provider's server for a licence to keep. [format]: a track of the Flux with its drmInitData. Blocks. */
    fun fetch(stream: Stream, format: Format): KeptLicence {
        // A session manager of its own: one already used to read the manifest fails here.
        val helper = OfflineLicenseHelper(widevineSessions(stream), DrmSessionEventListener.EventDispatcher())
        try {
            val keys = helper.downloadLicense(format)
            val left = helper.getLicenseDurationRemainingSec(keys).first
            return KeptLicence(Base64.encodeToString(keys, Base64.NO_WRAP), endsAt(left, now()))
        } finally {
            helper.release()
        }
    }

    /** Takes [keys] off the device. Android 8 and 9 cannot without asking the server: a few bytes stay there. */
    fun drop(keys: String) {
        if (Build.VERSION.SDK_INT < 29) return
        runCatching { MediaDrm(C.WIDEVINE_UUID).run { try { removeOfflineLicense(Base64.decode(keys, Base64.NO_WRAP)) } finally { close() } } }
    }

    companion object {
        private const val YEAR_S = 366L * 86_400

        /** « No end » is said by a missing value or by a huge one. */
        fun endsAt(secondsLeft: Long, now: Long): Long? =
            if (secondsLeft == C.TIME_UNSET || secondsLeft > YEAR_S) null else now + secondsLeft.coerceAtLeast(0) * 1000
    }
}
