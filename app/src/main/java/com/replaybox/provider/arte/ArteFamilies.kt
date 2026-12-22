package com.replaybox.provider.arte

import com.replaybox.core.model.Genre
import com.replaybox.core.model.Show
import com.replaybox.core.model.Titles
import com.replaybox.provider.arte.ArteLinks.Companion.ASK_AGAIN_MS
import java.time.Instant

/** An item of a listing or of the search, with the Genres it was found under. */
data class ArteListed(val item: ArteItem, val genres: Set<Genre>)

/** The Programmes of a listing, and what is left to ask Arte to group them better. */
data class ArteArrangement(
    val shows: List<Show>,
    /** One programme id per production whose collection is unknown, the most useful question first. */
    val toAsk: List<String>,
    /** Collections shown without their own picture and synopsis. */
    val toRead: List<String>,
    /** [ArteLinks] with what this listing showed: dates and groups. */
    val links: ArteLinks,
)

/**
 * Turns Arte's flat listings, which mix collections, their Épisodes and lone programmes, into
 * Programmes (SPEC « Provider Arte »). Pure. A family whose collection is not known yet is one
 * Programme all the same, its Épisodes grouped: nothing waits hidden for an answer.
 */
object ArteFamilies {

    fun arrange(listed: List<ArteListed>, known: ArteLinks, now: Long): ArteArrangement {
        val at = Instant.ofEpochMilli(now)
        val items = LinkedHashMap<String, ArteListed>()
        for (entry in listed) {
            val item = entry.item
            if (item.kind !in ArteParsers.KEPT_KINDS || (!item.isCollection && !item.isPlayable(at))) continue
            val seen = items[item.programId]
            items[item.programId] = seen?.copy(genres = seen.genres + entry.genres) ?: entry
        }

        val collections = known.collections.toMutableMap()
        for ((id, entry) in items) if (entry.item.isCollection) {
            val item = entry.item
            collections[id] = ArteLinks.Collection(
                item.title, now, item.synopsis ?: collections[id]?.synopsis, item.imageUrl ?: collections[id]?.imageUrl, read = true,
            )
        }
        val byTitle = collections.entries.groupBy({ Titles.normalize(it.value.title) }, { it.key })
            .mapNotNull { (title, ids) -> ids.singleOrNull()?.let { title to it } }.toMap()

        val parents = known.parents.toMutableMap()
        val families = LinkedHashMap<String, MutableList<ArteListed>>()
        val unknown = LinkedHashMap<String, MutableList<ArteListed>>()
        // Answered long ago: asked once more, after the productions Arte never told about.
        val old = LinkedHashMap<String, String>()
        for (entry in items.values) {
            val item = entry.item
            if (item.isCollection) {
                families.getOrPut(item.programId) { mutableListOf() }.add(0, entry)
                continue
            }
            // A festival numbers its concerts like Épisodes: each stays its own Programme.
            if (!item.looksLikeEpisode || (isConcert(entry) && item.part == null)) {
                families.getOrPut(LONE + item.programId) { mutableListOf() }.add(entry)
                continue
            }
            val answer = parents[item.production]?.copy(seenAt = now)?.also { parents[item.production] = it }
            val told = answer?.collectionId?.takeIf { it in collections }
            val collection = told ?: titled(item, byTitle)
            if (collection != null) {
                if (told != null && answer != null && now - answer.askedAt >= ASK_AGAIN_MS) old.putIfAbsent(item.production, item.programId)
                // Shown as a family of its own until now: its id must lead to the collection
                // (ArteProvider.currentId). Its title says so, Arte is asked in two weeks. Not against
                // Arte's own word: it lately said this production has no collection.
                val saidNone = answer != null && answer.collectionId == null && now - answer.askedAt < ASK_AGAIN_MS
                if (told == null && !saidNone && known.groupOf(item.programId) != null) {
                    parents[item.production] = ArteLinks.Parent(collection, askedAt = now, seenAt = now)
                }
                families.getOrPut(collection) { mutableListOf() }.add(entry)
                collections[collection] = collections.getValue(collection).copy(seenAt = now)
                continue
            }
            val pending = answer == null || answer.collectionId != null || now - answer.askedAt >= ASK_AGAIN_MS
            if (pending) unknown.getOrPut(item.production) { mutableListOf() }.add(entry)
            families.getOrPut(keyOf(item, answered = answer != null && answer.collectionId == null)) { mutableListOf() }.add(entry)
        }

        val groups = known.groups.toMutableMap()
        val merged = mergeSameTitle(families)
        reuseGroups(merged.filterKeys { it.startsWith(GROUP) }, parents, groups)
        val shows = merged.map { (key, members) ->
            when {
                key.startsWith(LONE) -> lone(members.single())
                key in collections && !key.startsWith(GROUP) -> collection(key, collections.getValue(key), members)
                else -> {
                    val group = group(groups[key], members, now)
                    groups[key] = group
                    grouped(group, members)
                }
            }
        }
        return ArteArrangement(
            shows = shows.distinctBy { it.id },
            toAsk = unknown.values
                // Only Séries lists collections, the one place an Épisode could sit beside its own.
                .sortedWith(
                    compareByDescending<List<ArteListed>> { family -> family.any { Genre.SERIES in it.genres } }
                        .thenByDescending { it.size },
                )
                .map { it.first().item.programId } + old.values,
            toRead = families.keys.filter { id -> collections[id]?.read == false },
            links = ArteLinks(parents, collections, groups),
        )
    }

    private const val LONE = "lone:"
    private const val GROUP = "group:"

    private val SEASON = Regex("""\s*[-–:]\s*saison \d+$""")

    private fun isConcert(entry: ArteListed) = entry.item.isConcert || Genre.CONCERTS_AND_SHOWS in entry.genres

    /** The collection named in either field: « Les hautes herbes (1/3) », or « Blow up » as the subtitle. */
    private fun titled(item: ArteItem, byTitle: Map<String, String>): String? {
        val title = Titles.normalize(item.baseTitle)
        return byTitle[title] ?: byTitle[title.replace(SEASON, "")] ?: item.subtitle?.let { byTitle[Titles.normalize(it)] }
    }

    /** Once Arte said a production has no collection, only the parts of one title still go together. */
    private fun keyOf(item: ArteItem, answered: Boolean): String =
        if (answered || item.part != null) GROUP + Titles.normalize(item.baseTitle) else GROUP + item.production

    /** Two unanswered productions of one title are one Programme, never two cards of the same name. */
    private fun mergeSameTitle(families: Map<String, List<ArteListed>>): Map<String, List<ArteListed>> {
        val merged = LinkedHashMap<String, MutableList<ArteListed>>()
        for ((key, members) in families) {
            val title = members.map { Titles.normalize(it.item.baseTitle) }.distinct().singleOrNull()
            val target = if (key.startsWith(GROUP) && title != null) GROUP + title else key
            merged.getOrPut(target) { mutableListOf() }.addAll(members)
        }
        return merged
    }

    /**
     * A family's key follows its titles, and changes when another Épisode is the listed one: its
     * group is then found again by a common member, else by its production while Arte has not
     * said that production has no collection. Each group serves one family, so ids stay unique.
     */
    private fun reuseGroups(
        families: Map<String, List<ArteListed>>,
        parents: Map<String, ArteLinks.Parent>,
        groups: MutableMap<String, ArteLinks.Group>,
    ) {
        fun move(key: String, found: (ArteLinks.Group) -> Boolean) {
            if (key in groups) return
            val old = groups.entries.firstOrNull { it.key !in families && found(it.value) }?.key ?: return
            groups[key] = groups.getValue(old)
            groups.remove(old)
        }
        for ((key, members) in families) {
            val ids = members.mapTo(HashSet()) { it.item.programId }
            move(key) { group -> group.members.any { it in ids } }
        }
        for ((key, members) in families) {
            val productions = members.map { it.item.production }.filterTo(HashSet()) { parents[it] == null }
            move(key) { group -> group.members.any { it.substringBefore('-') in productions } }
        }
    }

    private fun group(known: ArteLinks.Group?, members: List<ArteListed>, now: Long): ArteLinks.Group {
        val ids = members.map { it.item.programId }
        // Parts lead with the first one, anything else with the newest.
        val lead = known?.lead ?: if (members.all { it.item.part != null }) ids.minOf { it } else ids.first()
        return ArteLinks.Group(lead, (ids + known?.members.orEmpty()).distinct().take(MAX_MEMBERS), now)
    }

    // ---- Programmes ----

    /** The Programme [id] from its own page: [known] when it is a collection. Without Genres: no listing holds it. */
    fun fromPage(id: String, known: ArteLinks.Collection?, programme: ArteProgramme): Show? {
        val members = programme.items.map { ArteListed(it, emptySet()) }.ifEmpty { return null }
        return when {
            known != null -> collection(id, known, members)
            members.size == 1 -> lone(members.single()).copy(id = ArteParsers.showId(id))
            else -> grouped(ArteLinks.Group(id, emptyList(), 0), members)
        }
    }

    private fun lone(entry: ArteListed): Show = show(entry.item.programId, entry.item.title, entry.item, listOf(entry), poster = true)

    private fun grouped(group: ArteLinks.Group, members: List<ArteListed>): Show {
        val title = groupTitle(members)
        val face = members.firstOrNull { it.item.baseTitle == title }
        // The poster has the item's own title drawn on it: only good when it is the Programme's.
        return show(group.lead, title, (face ?: members.first()).item, members, poster = face != null)
    }

    /** What the members share: their title, else their subtitle (« Blow up »), else the newest one's title. */
    private fun groupTitle(members: List<ArteListed>): String =
        members.map { it.item.baseTitle }.distinct().singleOrNull()
            ?: members.map { it.item.subtitle }.distinct().singleOrNull()
            ?: members.first().item.baseTitle

    private fun collection(id: String, known: ArteLinks.Collection, members: List<ArteListed>): Show {
        val newest = members.firstOrNull { !it.item.isCollection } ?: members.first()
        val face = newest.item.copy(
            synopsis = known.synopsis,
            imageUrl = known.imageUrl ?: newest.item.imageUrl,
        )
        return show(id, known.title, face, members, poster = known.imageUrl != null)
    }

    private fun show(id: String, title: String, face: ArteItem, members: List<ArteListed>, poster: Boolean) = Show(
        id = ArteParsers.showId(id),
        title = title,
        posterUrl = if (poster) ArteParsers.image(face.imageUrl, ArteParsers.POSTER) else null,
        synopsis = face.synopsis,
        genres = members.flatMapTo(LinkedHashSet()) { it.genres },
        backdropUrl = ArteParsers.image(face.imageUrl, ArteParsers.BACKDROP),
        recencyAt = members.mapNotNull { it.item.start?.toEpochMilli() }.maxOrNull(),
    )

    private const val MAX_MEMBERS = 20
}
