package com.replaybox.app.ui

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.drm.DrmSession
import com.replaybox.core.account.AccountException
import com.replaybox.provider.api.RefreshPausedException
import com.replaybox.provider.api.UnreachableException
import com.replaybox.provider.arte.ArteHttpException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException

// « Connexion perdue » (SPEC « Lecteur du Direct », « Connexion perdue »): which failure is the
// network's, and when the Direct asks again by itself. What it does then is in LivePlayerModel.

/** Tells a failure of the connection from one of the Chaîne. */
@OptIn(UnstableApi::class)
internal object LiveConnection {

    /**
     * Whether [error], of a resolution or of the player, comes from the network: DNS, connection,
     * timeout, broken transfer, a licence request included; or any I/O error when the device is not
     * [online]. Never once a server answered: an HTTP status, a refused account, a certificate. Nor
     * a DRM or an unexpected error, online or not.
     */
    fun isCut(error: Throwable?, online: Boolean): Boolean {
        val causes = generateSequence(error) { it.cause }.take(MAX_CAUSES).toList()
        return when {
            causes.any(::isAnswer) -> false
            causes.any(::isNetwork) -> true
            online -> false
            else -> causes.any { it is IOException } && causes.none { it is RuntimeException || it is DrmSession.DrmSessionException }
        }
    }

    private fun isAnswer(error: Throwable): Boolean = when (error) {
        is HttpDataSource.InvalidResponseCodeException, is ArteHttpException, is AccountException,
        is CertificateException, is SSLPeerUnverifiedException, is SSLProtocolException, is RefreshPausedException,
        -> true
        else -> false
    }

    private fun isNetwork(error: Throwable): Boolean = when (error) {
        is PlaybackException -> error.errorCode in NETWORK_CODES
        is DataSourceException -> error.reason in NETWORK_CODES
        // Timeouts are InterruptedIOExceptions, refused and unreachable connections SocketExceptions.
        is UnknownHostException, is SocketException, is InterruptedIOException, is SSLException, is UnreachableException -> true
        // OkHttp, for a connection closed in the middle of an answer.
        is IOException -> error.message?.startsWith("unexpected end of stream") == true
        else -> false
    }

    private val NETWORK_CODES = setOf(
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    )

    /** A chain of causes may loop. */
    private const val MAX_CAUSES = 10
}

/**
 * When the Direct asks again by itself while « Connexion perdue » shows: 10, 20, 40, then every 60 s
 * after each failure, for [LIMIT_MS] in all. For a router that lost the internet: the box keeps its
 * Wi-Fi and nothing says that it is back. A network that comes back starts a new series, at once.
 * These calls reach the Providers, Arte included: two of them never start less than 10 s apart.
 * Times are of one clock that never jumps.
 */
internal class ReconnectPace {
    private var since: Long? = null
    private var asked = 0
    private var lastAt: Long? = null

    /** The connection failed, and no playback has proved it since. */
    val running: Boolean get() = since != null

    /** An attempt failed at [nowMs]: when the next one starts, null once the time is up. */
    fun next(nowMs: Long): Long? {
        val start = since ?: nowMs.also { since = it }
        val at = nowMs + STEPS_MS[minOf(asked, STEPS_MS.lastIndex)]
        if (at - start > LIMIT_MS) return null
        asked++
        return at
    }

    /** A network came back at [nowMs]: when to try it. */
    fun networkBack(nowMs: Long): Long {
        since = nowMs
        asked = 0
        return maxOf(nowMs, lastAt?.plus(STEPS_MS.first()) ?: nowMs)
    }

    fun onAttempt(nowMs: Long) {
        lastAt = nowMs
    }

    /** The connection is proved, or the viewer asked for something else. */
    fun reset() {
        since = null
        asked = 0
    }

    companion object {
        private val STEPS_MS = longArrayOf(10_000, 20_000, 40_000, 60_000)
        const val LIMIT_MS = 10 * 60_000L
    }
}
