package com.replaybox.core.sync

import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * The Sync file (ADR 0003): one per Google account, every Profile of the household, each with
 * its settings, Progress, pins and « À suivre » dismissals. Deletions stay as dated tombstones
 * ([SyncProfile.deletedAt] and each row's `deletedAt`) so the other devices delete too.
 *
 * Never in it: the broadcasters' credentials, the max quality, Downloads, the catalogue cache,
 * Santé, and which Profile a device shows (all device-wide or device-only).
 */
@Serializable
data class SyncDocument(
    /** [SyncCodec.FORMAT] when written by this version; a greater one is refused ([SyncCodec.Decoded.TooNew]). */
    val format: Int = SyncCodec.FORMAT,
    /**
     * The latest date (epoch ms) any merge of this household saw, rows since dropped included.
     * It anchors the tombstone garbage collection to the household's data rather than to one
     * device's clock ([SyncMerge.merge]). 0 in a device's own snapshot: only merges set it.
     */
    val newestAt: Long = 0,
    val profiles: List<SyncProfile> = emptyList(),
) {
    /** The same content in a stable order: Profiles by id, rows by key. */
    fun canonical(): SyncDocument = copy(
        profiles = profiles.map { profile ->
            profile.copy(
                progress = profile.progress.sortedBy { it.episodeId },
                favorites = profile.favorites.sortedBy { it.showId },
                dismissals = profile.dismissals.sortedBy { it.showId },
            )
        }.sortedBy { it.id },
    )
}

/** A Profile and its rows. The rows carry no profile id: the enclosing Profile gives it. */
@Serializable
data class SyncProfile(
    val id: String,
    val name: String,
    val colorIndex: Int,
    val createdAt: Long,
    val updatedAt: Long,
    /** Set when the Profile was deleted: it then has no settings and no rows. */
    val deletedAt: Long? = null,
    /** Null: the Profile never changed its settings (today's defaults). */
    val settings: SyncSettings? = null,
    /** Null: the Profile never chose a region or a territory. */
    val region: SyncRegion? = null,
    val progress: List<SyncProgress> = emptyList(),
    val favorites: List<SyncFavorite> = emptyList(),
    val dismissals: List<SyncDismissal> = emptyList(),
)

/** Subtitles and audio of a Profile, merged as one unit (enum names, as stored in `profile_settings`). */
@Serializable
data class SyncSettings(
    val subtitlesOn: Boolean,
    val subtitleKind: String,
    val subtitleSize: String,
    val subtitleBackground: String,
    val audio: String? = null,
    val updatedAt: Long,
)

/**
 * « Ma région » and « Mon territoire » of a Profile (1.6.0): Chaîne ids, null for « Aucune ». Merged
 * apart, each with its date, 0 when the Profile never chose it.
 */
@Serializable
data class SyncRegion(
    val region: String? = null,
    val territory: String? = null,
    val regionAt: Long = 0,
    val territoryAt: Long = 0,
)

/** A Progress row, with the Programme context the Home « Reprendre » rail needs. */
@Serializable
data class SyncProgress(
    val episodeId: String,
    val positionSeconds: Long,
    val durationSeconds: Int? = null,
    val updatedAt: Long,
    val showId: String? = null,
    val showTitle: String? = null,
    val episodeTitle: String? = null,
    val thumbnailUrl: String? = null,
    /** « Marquer comme non vu ». */
    val deletedAt: Long? = null,
)

/** A pinned Programme. */
@Serializable
data class SyncFavorite(
    val showId: String,
    val addedAt: Long,
    val updatedAt: Long,
    /** Unpinned. */
    val deletedAt: Long? = null,
)

/** « Retirer de la liste » for a Programme. */
@Serializable
data class SyncDismissal(
    val showId: String,
    val episodeId: String,
    val updatedAt: Long,
    val deletedAt: Long? = null,
)

/** Reads and writes the Sync file. */
object SyncCodec {

    /** Format this version reads and writes. A breaking change of the document bumps it. */
    const val FORMAT = 1

    /**
     * Unknown fields are ignored, so a later version may add optional ones without a new format.
     * Defaults are written: the bytes of a document never depend on which values are defaults.
     */
    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    sealed interface Decoded {
        data class Ok(val document: SyncDocument) : Decoded

        /** Written by a newer Replaybox: never merged into, never overwritten. */
        data class TooNew(val format: Int) : Decoded

        /** Not a Sync document (truncated, no format, wrong shape): never overwritten either. */
        data class Unreadable(val reason: String) : Decoded
    }

    fun decode(text: String): Decoded {
        val root = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (error: SerializationException) {
            return Decoded.Unreadable(error.message ?: "not JSON")
        } ?: return Decoded.Unreadable("not a JSON object")
        // The format first: a newer format may have any shape.
        val format = runCatching { root["format"]?.jsonPrimitive?.intOrNull }.getOrNull()
            ?: return Decoded.Unreadable("no format")
        if (format > FORMAT) return Decoded.TooNew(format)
        if (format < 1) return Decoded.Unreadable("format $format")
        return try {
            Decoded.Ok(json.decodeFromJsonElement(SyncDocument.serializer(), root))
        } catch (error: SerializationException) {
            Decoded.Unreadable(error.message ?: "bad shape")
        } catch (error: IllegalArgumentException) {
            Decoded.Unreadable(error.message ?: "bad shape")
        }
    }

    /** [document] in its canonical order: the same content always gives the same bytes. */
    fun encode(document: SyncDocument): String = json.encodeToString(SyncDocument.serializer(), document.canonical())
}
