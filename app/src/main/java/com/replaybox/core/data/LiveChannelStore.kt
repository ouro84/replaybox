package com.replaybox.core.data

import android.content.Context
import com.replaybox.core.model.LiveAntenna
import com.replaybox.core.model.LiveChannel
import com.replaybox.core.model.LiveChannelId
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** The last known Chaînes in Direct by source group, so the row shows at once. Never a programme. */
interface LiveChannelStore {
    fun read(): Map<String, List<LiveChannel>>

    fun write(channels: Map<String, List<LiveChannel>>)
}

/** One JSON object: group id to its Chaînes (id, name, number, logo; for a local antenna, its place, network and short name). */
internal object LiveChannelCodec {

    @Serializable
    private data class Row(
        val id: String,
        val name: String,
        val number: Int,
        val logo: String? = null,
        val place: Int? = null,
        val network: String? = null,
        val short: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(channels: Map<String, List<LiveChannel>>): String =
        json.encodeToString(channels.mapValues { (_, list) -> list.map(::row) })

    private fun row(channel: LiveChannel) = Row(
        channel.id.value,
        channel.name,
        channel.number,
        channel.logoUrl,
        channel.place.takeIf { it != channel.number },
        channel.antenna?.network,
        channel.antenna?.name,
    )

    private fun channel(row: Row) = LiveChannel(
        LiveChannelId(row.id),
        row.name,
        row.number,
        row.logo,
        now = null,
        place = row.place ?: row.number,
        antenna = if (row.network != null && row.short != null) LiveAntenna(row.network, row.short) else null,
    )

    /** An unreadable text is an empty list: the next refresh writes it anew. */
    fun decode(text: String): Map<String, List<LiveChannel>> = try {
        json.decodeFromString<Map<String, List<Row>>>(text).mapValues { (_, rows) ->
            rows.map(::channel)
        }
    } catch (_: SerializationException) {
        emptyMap()
    }
}

/** Plain SharedPreferences (`replaybox_live` file): the same for every Profile, nothing sensitive. */
class SharedPrefsLiveChannelStore(context: Context) : LiveChannelStore {
    private val prefs by lazy { context.getSharedPreferences("replaybox_live", Context.MODE_PRIVATE) }

    override fun read(): Map<String, List<LiveChannel>> =
        prefs.getString(KEY, null)?.let(LiveChannelCodec::decode).orEmpty()

    override fun write(channels: Map<String, List<LiveChannel>>) {
        prefs.edit().putString(KEY, LiveChannelCodec.encode(channels)).apply()
    }

    private companion object {
        const val KEY = "channels"
    }
}
