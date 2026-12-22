package com.replaybox.provider.arte

import android.content.Context
import com.replaybox.provider.francetv.FtvJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/**
 * What Arte already said about how its programmes belong together, kept on the device so that no
 * question is asked twice. The listing never says which collection an Épisode comes from, only
 * the programme's own page does, one request each. Nothing personal in it.
 */
@Serializable
data class ArteLinks(
    /** By production number: `098037` for 098037-001-A to 098037-003-A. */
    val parents: Map<String, Parent> = emptyMap(),
    /** By collection id (`RC-…`). */
    val collections: Map<String, Collection> = emptyMap(),
    /** Programmes made of several listed items without a known collection, by [ArteFamilies] key. */
    val groups: Map<String, Group> = emptyMap(),
) {
    /** The collection of a production; a null [collectionId] is an answer too: it has none. */
    @Serializable
    data class Parent(val collectionId: String?, val askedAt: Long, val seenAt: Long)

    @Serializable
    data class Collection(
        val title: String,
        val seenAt: Long,
        val synopsis: String? = null,
        val imageUrl: String? = null,
        /** Its own page was read: a missing image or synopsis is then final. */
        val read: Boolean = false,
    )

    /** [lead] names the Programme (its ShowId) and never changes, so a pin or a Progression keeps pointing at it. */
    @Serializable
    data class Group(val lead: String, val members: List<String>, val seenAt: Long)

    fun groupOf(programId: String): Group? =
        groups.values.firstOrNull { it.lead == programId } ?: groups.values.firstOrNull { programId in it.members }

    /** Without what no listing or page showed for [KEEP_MS]. */
    fun pruned(now: Long): ArteLinks = ArteLinks(
        parents = parents.filterValues { now - it.seenAt < KEEP_MS },
        collections = collections.filterValues { now - it.seenAt < KEEP_MS },
        groups = groups.filterValues { now - it.seenAt < KEEP_MS },
    )

    companion object {
        /** Longer than most programmes stay online. */
        const val KEEP_MS = 180L * 24 * 60 * 60 * 1000

        /** A production without a collection is asked about again after this: Arte may have made one. */
        const val ASK_AGAIN_MS = 14L * 24 * 60 * 60 * 1000
    }
}

interface ArteLinksStore {
    fun load(): ArteLinks
    fun save(links: ArteLinks)
}

class InMemoryArteLinksStore(private var links: ArteLinks = ArteLinks()) : ArteLinksStore {
    @Synchronized override fun load(): ArteLinks = links

    @Synchronized override fun save(links: ArteLinks) {
        this.links = links
    }
}

/** Device store: SharedPreferences file `replaybox_arte`. Unreadable content counts as empty: Arte is asked again. */
class SharedPrefsArteLinksStore(context: Context) : ArteLinksStore {
    private val prefs by lazy { context.applicationContext.getSharedPreferences("replaybox_arte", Context.MODE_PRIVATE) }

    override fun load(): ArteLinks =
        prefs.getString(KEY, null)
            ?.let { runCatching { FtvJson.json.decodeFromString(ArteLinks.serializer(), it) }.getOrNull() }
            ?: ArteLinks()

    override fun save(links: ArteLinks) {
        prefs.edit().putString(KEY, FtvJson.json.encodeToString(links)).apply()
    }

    private companion object {
        const val KEY = "links"
    }
}
