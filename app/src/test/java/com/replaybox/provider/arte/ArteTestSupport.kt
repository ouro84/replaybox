package com.replaybox.provider.arte

import kotlinx.coroutines.delay
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/** The day the fixtures were recorded. */
val ARTE_NOW: Instant = Instant.parse("2026-12-22T13:00:00Z")

fun arteFixture(name: String): String =
    (object {}.javaClass.getResourceAsStream("/fixtures/$name") ?: throw AssertionError("fixture not found: $name"))
        .readBytes().decodeToString()

const val EMPTY_ZONE = """{"data":[]}"""

/** Arte without a network: answers by URL fragment, 404 for the rest; counts what it is asked. */
class FakeArte(private val answers: MutableMap<String, String> = linkedMapOf()) : ArteTransport {
    val urls: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
    val failing: MutableMap<String, IOException> = linkedMapOf()
    var delayMs = 0L
    var mostParallel = 0
    private val running = AtomicInteger()

    fun on(fragment: String, body: String) = apply { answers[fragment] = body }

    fun fail(fragment: String, error: IOException = ArteHttpException(503)) = apply { failing[fragment] = error }

    fun count(fragment: String) = urls.count { fragment in it }

    override suspend fun get(url: String): String {
        urls += url
        val now = running.incrementAndGet()
        synchronized(this) { mostParallel = maxOf(mostParallel, now) }
        try {
            if (delayMs > 0) delay(delayMs)
            failing.entries.firstOrNull { it.key in url }?.let { throw it.value }
            return answers.entries.firstOrNull { it.key in url }?.value ?: throw ArteHttpException(404)
        } finally {
            running.decrementAndGet()
        }
    }
}

/** An item as the listing gives it. */
fun arteItem(
    id: String,
    title: String,
    subtitle: String? = null,
    kind: String = if (id.startsWith("RC-")) "TV_SERIES" else "SHOW",
    start: String = "2026-12-20T04:00:00Z",
    playable: Boolean = true,
    genreId: Int = 1,
    parents: String = "",
): String {
    val sub = subtitle?.let { "\"$it\"" } ?: "null"
    return """{"programId":"$id","title":"$title","subtitle":$sub,"kind":{"code":"$kind"},"duration":3000,
        "shortDescription":"À propos de $title","genre":{"id":$genreId},
        "availability":{"start":"$start","end":"2027-12-20T04:00:00Z","hasVideoStreams":$playable},
        "mainImage":{"url":"https://img/$id/__SIZE__?type=TEXT"},"parentCollections":[$parents]}"""
}

fun arteZone(vararg items: String) = """{"data":[${items.joinToString(",")}]}"""

fun arteParent(id: String, title: String, type: String = "MAGAZINE") =
    """{"catalogType":"$type","kind":"$type","programId":"$id","title":"$title","url":"https://www.arte.tv/fr/videos/$id/x/"}"""

fun arteProgramPage(item: String, vararg next: String): String =
    """{"zones":[{"code":"program_playNext_x","content":${arteZone(*next)}},{"code":"program_content_x","content":${arteZone(item)}}]}"""

fun arteCollectionPage(id: String, title: String, kind: String, vararg videos: String): String =
    """{"metadata":{"title":"$title"},"zones":[
        {"code":"collection_content_$id","content":{"data":[{"title":"$title","kind":{"code":"$kind"},
          "shortDescription":"Tout sur $title","mainImage":{"url":"https://img/$id/__SIZE__"}}]}},
        {"code":"collection_videos_$id","content":${arteZone(*videos)}}]}"""
