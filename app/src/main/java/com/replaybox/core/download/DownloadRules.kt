package com.replaybox.core.download

import com.replaybox.provider.arte.ArteParsers
import com.replaybox.provider.francetv.FtvParsers
import com.replaybox.provider.m6.M6Parsers
import com.replaybox.provider.rmc.RmcParsers
import com.replaybox.provider.tv5monde.Tv5Parsers

/**
 * What a downloaded file is stored under. Media3 would use the whole address, signature included:
 * an address signed again would then download everything twice (SPEC « Essai : lire sans réseau »).
 */
object DownloadKeys {
    private val HOST = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://[^/?#]*")
    private val FRANCE_TV_TOKEN = Regex("^https?://[^/]+\\.ftven\\.fr/[^/]+(?=/ftv/)")

    /** « <episodeId>|<path> »: no host (M6+ redirects to one of several), no query, no path token. */
    fun of(episodeId: String, address: String): String {
        val bare = address.substringBefore('#').substringBefore('?')
        val path = if (FRANCE_TV_TOKEN.containsMatchIn(bare)) bare.replace(FRANCE_TV_TOKEN, "") else bare.replace(HOST, "")
        return prefix(episodeId) + path
    }

    fun belongsTo(key: String, episodeId: String): Boolean = key.startsWith(prefix(episodeId))

    private fun prefix(episodeId: String) = "$episodeId|"
}

/** What an Épisode will weigh at 720p, before anything is asked from its Provider. */
object DownloadSizes {
    /** Bytes per hour, rounded from what 2 minutes weighed (SPEC « Essai : lire sans réseau »). */
    private const val FRANCE_TV = 450_000_000L
    private const val TF1 = 500_000_000L
    private const val ARTE = 600_000_000L
    private const val M6 = 1_300_000_000L

    /** Null when the length is unknown. */
    fun estimate(episodeId: String, durationSeconds: Int?): Long? {
        if (durationSeconds == null || durationSeconds <= 0) return null
        val hour = when {
            episodeId.startsWith(FtvParsers.ID_PREFIX) -> FRANCE_TV
            episodeId.startsWith(M6Parsers.ID_PREFIX) -> M6
            episodeId.startsWith(ArteParsers.ID_PREFIX) -> ARTE
            else -> TF1
        }
        return hour * durationSeconds / 3600
    }
}

object DownloadOffer {
    /** Not RMC+ nor TV5MONDE+: whether their licence may be kept was not measured, and some of TV5MONDE+ say `downloadBlocked`. */
    fun allows(episodeId: String): Boolean = NONE.none { episodeId.startsWith(it) }

    private val NONE = listOf(RmcParsers.ID_PREFIX, Tv5Parsers.ID_PREFIX)
}

/** Room on the device: the downloads never take the last [KEPT_FREE] bytes. */
object DownloadSpace {
    const val KEPT_FREE = 500_000_000L

    fun fits(needed: Long, free: Long): Boolean = free - needed >= KEPT_FREE
}
