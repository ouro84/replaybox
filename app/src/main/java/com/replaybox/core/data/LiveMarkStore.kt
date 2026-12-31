package com.replaybox.core.data

import android.content.Context
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.ShowId
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** « Vu » set at [markedAt] in Direct by [profile], on an Épisode the replay did not have yet. */
data class WaitingMark(val profile: String, val airing: Airing, val showTitle: String, val endAt: Long, val markedAt: Long)

/** [automatic]: the Profiles whose Épisodes followed in Direct are marked by themselves. */
data class LiveMarkState(val waiting: List<WaitingMark> = emptyList(), val automatic: Set<String> = emptySet())

/** This device only: never part of the Synchro. */
interface LiveMarkStore {
    fun read(): LiveMarkState
    fun write(state: LiveMarkState)
}

internal object LiveMarkCodec {
    @Serializable
    private data class Row(
        val profile: String,
        val show: String,
        val episode: String? = null,
        val startAt: Long,
        val title: String,
        val endAt: Long,
        val markedAt: Long,
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(waiting: List<WaitingMark>): String = json.encodeToString(
        waiting.map {
            Row(it.profile, it.airing.show.value, it.airing.episode?.value, it.airing.startAt, it.showTitle, it.endAt, it.markedAt)
        },
    )

    /** An unreadable text is an empty list. */
    fun decode(text: String): List<WaitingMark> = try {
        json.decodeFromString<List<Row>>(text).map {
            WaitingMark(it.profile, Airing(ShowId(it.show), it.episode?.let(::EpisodeId), it.startAt), it.title, it.endAt, it.markedAt)
        }
    } catch (_: SerializationException) {
        emptyList()
    }
}

/** Plain SharedPreferences (`replaybox_live_marks` file). */
class SharedPrefsLiveMarkStore(context: Context) : LiveMarkStore {
    private val prefs by lazy { context.getSharedPreferences("replaybox_live_marks", Context.MODE_PRIVATE) }

    override fun read() = LiveMarkState(
        waiting = prefs.getString(WAITING, null)?.let(LiveMarkCodec::decode).orEmpty(),
        automatic = prefs.getStringSet(AUTOMATIC, null).orEmpty().toSet(),
    )

    override fun write(state: LiveMarkState) {
        prefs.edit().putString(WAITING, LiveMarkCodec.encode(state.waiting)).putStringSet(AUTOMATIC, state.automatic).apply()
    }

    private companion object {
        const val WAITING = "waiting"
        const val AUTOMATIC = "automatic"
    }
}
