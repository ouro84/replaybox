package com.replaybox.provider.tv5monde

import com.replaybox.core.model.ShowId
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException
import java.time.Instant

/** The day the fixtures were recorded. */
val TV5_NOW: Instant = Instant.parse("2027-01-01T13:00:00Z")

fun tv5Fixture(name: String): String =
    (object {}.javaClass.getResourceAsStream("/fixtures/$name") ?: throw AssertionError("fixture not found: $name"))
        .readBytes().decodeToString()

/**
 * The page of films as the listing gives it. It was saved without `products`, before the app asked for
 * them: each publication gets the one of France here.
 */
fun tv5Films(): String = tv5Fixture("tv5_movies_page1.json")
    .replace("\"publicationDate\"", "\"products\": [\"channel-61_74079A\"], \"publicationDate\"")

/** TV5MONDE+ without a network: answers by URL fragment, 404 for the rest; keeps what it was asked. */
class FakeTv5 : Tv5Transport {
    val requests: MutableList<Tv5Request> = java.util.Collections.synchronizedList(ArrayList())
    private val answers = LinkedHashMap<String, (Tv5Request) -> String>()

    /** Held back until completed, when set. */
    var gate: CompletableDeferred<Unit>? = null

    val urls: List<String> get() = requests.map { it.url }

    fun on(fragment: String, body: String) = answer(fragment) { body }

    fun fail(fragment: String, error: IOException = Tv5HttpException(503)) = answer(fragment) { throw error }

    /** The last answer given for [fragment] stands. */
    fun answer(fragment: String, body: (Tv5Request) -> String) = apply { answers[fragment] = body }

    fun count(fragment: String) = urls.count { fragment in it }

    override suspend fun send(request: Tv5Request): String {
        requests += request
        gate?.await()
        val answer = answers.entries.firstOrNull { it.key in request.url }?.value ?: throw Tv5HttpException(404, "UNKNOWN_ASSET")
        return answer(request)
    }
}

fun tv5Show(asset: String) = ShowId("tv5:$asset")

/** A title as the listing gives it. */
fun tv5Item(asset: String, title: String = "Titre $asset", type: String = "TV_SHOW"): String =
    """{"assetId":"$asset","type":"$type","tags":[],"publications":[{"products":["channel-61_74079A"]}],"localized":[{"locale":"fr","title":"$title","images":[]}]}"""

fun tv5Page(total: Int, vararg items: String): String = """{"items":[${items.joinToString(",")}],"pageNumber":1,"pageSize":100,"totalCount":$total}"""
