package com.replaybox.core.download

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Téléchargement (glossary): one Épisode kept on this device. The file is common to the Profiles in
 * [owners], each of which asked for it. Everything a screen shows is here: neither the network nor the
 * catalogue cache is needed.
 */
@Serializable
data class DownloadRecord(
    val episodeId: String,
    val showId: String,
    val showTitle: String,
    val episodeTitle: String,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val thumbnailUrl: String? = null,
    val durationSeconds: Int? = null,
    /** End of the replay, epoch ms; null when the Provider gives none. */
    val availableUntil: Long? = null,
    val owners: List<String>,
    val addedAt: Long,
    /** When the owners that came after the first asked for it. */
    val since: Map<String, Long> = emptyMap(),
    /** The audio description comes along: the Profile that asked listens to it. */
    val description: Boolean = false,
    /** Null until its Flux was resolved once. */
    val source: DownloadSource? = null,
    /** Epoch ms; null until every byte is here. */
    val completedAt: Long? = null,
    /** Why it stopped for good, when Media3 alone cannot tell. */
    val failure: DownloadFailure? = null,
) {
    fun askedAt(profileId: String): Long = since[profileId] ?: addedAt
}

/** How to play the stored file: never sent anywhere, its address is only the name of the manifest. */
@Serializable
data class DownloadSource(
    val manifestUrl: String,
    val hls: Boolean,
    /** Media3's StreamKeys, « period.group.track ». */
    val tracks: List<String>,
    /** The persistent licence's keySetId, base64; null for a Flux without DRM. */
    val licence: String? = null,
    /** Epoch ms; null for a licence without an end. */
    val licenceEndsAt: Long? = null,
    /** Subtitles apart from the manifest, stored with the rest. */
    val subtitleUrl: String? = null,
    val subtitleLanguage: String? = null,
)

enum class DownloadFailure {
    NETWORK,
    SPACE,
    UNAVAILABLE,

    /** Not from this country. */
    BLOCKED,

    /** The Provider does not let this Épisode be kept. */
    REFUSED,

    /** The Provider's account is missing or no longer accepted. */
    ACCOUNT,
}

/**
 * The Téléchargements of this device, in the order they were asked for. Every change is on the disk when
 * it returns. [onLicenceGone] is told each licence no record names any more: the device may forget it.
 */
class DownloadStore(private val file: File, private val onLicenceGone: (String) -> Unit = {}) {
    private val root = readRoot()
    private val state = MutableStateFlow(readRecords())
    @Volatile private var refused: Set<String> = (root?.get(REFUSED) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }.toSet()
    val records: StateFlow<List<DownloadRecord>> = state

    fun get(episodeId: String): DownloadRecord? = state.value.firstOrNull { it.episodeId == episodeId }

    /** Adds [record], or replaces the one of the same Épisode in its place. */
    fun put(record: DownloadRecord) = edit { all ->
        if (all.any { it.episodeId == record.episodeId }) all.map { if (it.episodeId == record.episodeId) record else it } else all + record
    }

    /** Nothing happens when the Épisode has no record (any more). */
    fun update(episodeId: String, change: (DownloadRecord) -> DownloadRecord) = edit { all ->
        all.map { if (it.episodeId == episodeId) change(it) else it }
    }

    fun remove(episodeId: String) = edit { all -> all.filter { it.episodeId != episodeId } }

    /** The Épisodes a Provider does not let be kept: nobody is offered to download them again. */
    @Synchronized
    fun refuse(episodeId: String) {
        if (episodeId in refused) return
        refused = refused + episodeId
        write(state.value)
    }

    /** Also while the row that says so is still there, whoever asked for it. Read by screens: never waits for a write. */
    fun isRefused(episodeId: String): Boolean =
        episodeId in refused || get(episodeId)?.let { it.completedAt == null && it.failure == DownloadFailure.REFUSED } == true

    /** Several changes in one write. */
    @Synchronized
    fun edit(block: (List<DownloadRecord>) -> List<DownloadRecord>) {
        val next = block(state.value)
        if (next == state.value) return
        val gone = licences(state.value) - licences(next)
        write(next)
        state.value = next
        gone.forEach(onLicenceGone)
    }

    private fun licences(records: List<DownloadRecord>): Set<String> = records.mapNotNull { it.source?.licence }.toSet()

    /**
     * Beside, on the disk for good, then renamed: a cut leaves the former file whole. An empty list
     * would take every downloaded file with it.
     */
    private fun write(records: List<DownloadRecord>) {
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        val root = buildJsonObject {
            put("version", JsonPrimitive(1))
            put(REFUSED, JsonArray(refused.map(::JsonPrimitive)))
            put("records", JsonArray(records.map { JSON.encodeToJsonElement(it) }))
        }
        FileOutputStream(part).use {
            it.write(root.toString().toByteArray())
            it.fd.sync()
        }
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun readRoot(): JsonObject? = runCatching { JSON.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull()

    /** What can be read: a broken record is left out, a broken file is an empty list. */
    private fun readRecords(): List<DownloadRecord> {
        return (root?.get("records") as? JsonArray).orEmpty().mapNotNull { runCatching { JSON.decodeFromJsonElement<DownloadRecord>(it) }.getOrNull() }
    }

    private companion object {
        const val REFUSED = "refused"
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
