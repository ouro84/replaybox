package com.replaybox.core.google

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Hands out a valid access token; [GoogleAccount] in the app, a fake in tests. */
interface AccessTokens {
    /** [forceRefresh]: the last token was refused (401), get a new one. */
    suspend fun accessToken(forceRefresh: Boolean = false): GoogleResult<String>
}

/**
 * The sync file in Drive. [version] is Drive's « monotonically increasing version number » of the
 * file: it changes on every write, from any device. [modifiedTime] is RFC 3339, for display.
 */
data class DriveFile(val id: String, val version: Long, val modifiedTime: String?)

/** A downloaded sync file: its [file] metadata (read before the content) and its [text]. */
data class DriveContent(val file: DriveFile, val text: String)

/**
 * The Synchro's single file in the user's Drive `appDataFolder` (ADR 0003), over Drive REST v3 —
 * no Google client library. Every call carries a Bearer token from [tokens]; a 401 refreshes it once
 * and retries. Shapes follow Google's documentation, to measure at the first device sign-in (SPEC
 * « Google (Synchro) »). The content is opaque text here: the format belongs to `core.sync`.
 */
class DriveAppDataClient(
    private val tokens: AccessTokens,
    private val http: OkHttpClient = defaultGoogleHttpClient(),
    private val fileName: String = SYNC_FILE_NAME,
) {

    /**
     * The sync file, or null when no device has written one yet. Two devices signing in at once can
     * each create a copy: the oldest (`createdTime`) wins, every device picks the same one, and
     * [clear] removes them all.
     */
    suspend fun find(): GoogleResult<DriveFile?> =
        authorized("files.list") { DriveApi.listRequest(it, fileName) }
            .andThen { DriveApi.parseList(it).map { files -> files.firstOrNull() } }

    /**
     * Downloads [fileId]: metadata first, then content. A write landing in between leaves [DriveContent.file]
     * with an older version than the text, so a conditional [update] refuses and the caller merges again:
     * the safe direction.
     */
    suspend fun download(fileId: String): GoogleResult<DriveContent> =
        metadata(fileId).andThen { file ->
            authorized("files.get media") { DriveApi.mediaRequest(it, fileId) }
                .andThen { answer -> DriveApi.expectSuccess(answer, "files.get media") }
                .map { answer -> DriveContent(file, answer.body) }
        }

    /** Creates the sync file in `appDataFolder` with [text] (multipart upload). */
    suspend fun create(text: String): GoogleResult<DriveFile> =
        authorized("files.create") { DriveApi.createRequest(it, fileName, text) }
            .andThen { DriveApi.parseFile(it, "files.create") }

    /**
     * Replaces the content of [fileId] with [text] (media upload). With [expectedVersion], first checks
     * that the file is still at that version and answers [GoogleFailure.CONFLICT] otherwise. Drive v3
     * has no write precondition (no If-Match on files.update): this check-then-write narrows the race
     * to the time between the two calls, it does not close it.
     */
    suspend fun update(fileId: String, text: String, expectedVersion: Long? = null): GoogleResult<DriveFile> {
        if (expectedVersion != null) {
            when (val current = metadata(fileId)) {
                is GoogleResult.Err -> return current
                is GoogleResult.Ok -> if (current.value.version != expectedVersion) {
                    return GoogleResult.Err(
                        GoogleFailure.CONFLICT,
                        "files.update: version ${current.value.version}, expected $expectedVersion",
                    )
                }
            }
        }
        return authorized("files.update") { DriveApi.updateRequest(it, fileId, text) }
            .andThen { DriveApi.parseFile(it, "files.update") }
    }

    /** « Effacer les données synchronisées »: deletes every copy of the sync file; answers how many went. */
    suspend fun clear(): GoogleResult<Int> {
        val files = when (val listed = authorized("files.list") { DriveApi.listRequest(it, fileName) }.andThen(DriveApi::parseList)) {
            is GoogleResult.Err -> return listed
            is GoogleResult.Ok -> listed.value
        }
        var deleted = 0
        for (file in files) {
            val answer = when (val sent = authorized("files.delete") { DriveApi.deleteRequest(it, file.id) }) {
                is GoogleResult.Err -> return sent
                is GoogleResult.Ok -> sent.value
            }
            when {
                answer.isSuccessful -> deleted++
                answer.code == 404 -> Unit // already deleted by another device
                else -> return DriveApi.failure(answer, "files.delete")
            }
        }
        return GoogleResult.Ok(deleted)
    }

    private suspend fun metadata(fileId: String): GoogleResult<DriveFile> =
        authorized("files.get") { DriveApi.metadataRequest(it, fileId) }
            .andThen { DriveApi.parseFile(it, "files.get") }

    /** Sends [build] with a token; a 401 forces one refresh and one retry, a second 401 needs a sign-in. */
    private suspend fun authorized(step: String, build: (String) -> Request): GoogleResult<HttpAnswer> {
        var forceRefresh = false
        repeat(2) {
            val token = when (val t = tokens.accessToken(forceRefresh)) {
                is GoogleResult.Err -> return t
                is GoogleResult.Ok -> t.value
            }
            val answer = when (val sent = http.send(build(token), step)) {
                is GoogleResult.Err -> return sent
                is GoogleResult.Ok -> sent.value
            }
            if (answer.code != 401) return GoogleResult.Ok(answer)
            forceRefresh = true
        }
        return GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, "$step: HTTP 401 after a token refresh")
    }

    companion object {
        /** Name of the Synchro's single file in `appDataFolder`. */
        const val SYNC_FILE_NAME = "replaybox-sync.json"
    }
}

/** Pure request builders and parsers of Drive REST v3 (SPEC « Google (Synchro) »). */
internal object DriveApi {
    const val FILES_URL = "https://www.googleapis.com/drive/v3/files"
    const val UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"
    const val ABOUT_URL = "https://www.googleapis.com/drive/v3/about"
    const val APP_DATA_FOLDER = "appDataFolder"
    const val FILE_FIELDS = "id,name,version,modifiedTime"
    const val LIST_FIELDS = "files(id,name,version,modifiedTime,createdTime)"

    private val JSON = "application/json; charset=UTF-8".toMediaType()

    /** Reasons of a 403 that mean « later »: rate limits and quotas. */
    private val RETRY_REASONS = setOf(
        "userRateLimitExceeded", "rateLimitExceeded", "dailyLimitExceeded", "quotaExceeded", "storageQuotaExceeded",
        "sharingRateLimitExceeded", "backendError",
    )

    /** Reasons of a 403 that mean the grant no longer covers the call. */
    private val SIGN_IN_REASONS = setOf("insufficientPermissions", "authError")

    fun listRequest(token: String, fileName: String): Request = get(
        token,
        FILES_URL.toHttpUrl().newBuilder()
            .addQueryParameter("spaces", APP_DATA_FOLDER)
            .addQueryParameter("q", "name = '${fileName.replace("'", "\\'")}' and trashed = false")
            .addQueryParameter("orderBy", "createdTime")
            .addQueryParameter("fields", LIST_FIELDS)
            .addQueryParameter("pageSize", "10")
            .build(),
    )

    fun metadataRequest(token: String, fileId: String): Request =
        get(token, fileUrl(FILES_URL, fileId).addQueryParameter("fields", FILE_FIELDS).build())

    fun mediaRequest(token: String, fileId: String): Request =
        get(token, fileUrl(FILES_URL, fileId).addQueryParameter("alt", "media").build())

    fun createRequest(token: String, fileName: String, text: String): Request {
        val metadata = buildJsonObject {
            put("name", fileName)
            put("parents", buildJsonArray { add(JsonPrimitive(APP_DATA_FOLDER)) })
            put("mimeType", "application/json")
        }
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadata.toString().toRequestBody(JSON))
            .addPart(text.toRequestBody(JSON))
            .build()
        val url = UPLOAD_URL.toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", FILE_FIELDS)
            .build()
        return Request.Builder().url(url).header("Authorization", "Bearer $token").post(body).build()
    }

    fun updateRequest(token: String, fileId: String, text: String): Request {
        val url = fileUrl(UPLOAD_URL, fileId)
            .addQueryParameter("uploadType", "media")
            .addQueryParameter("fields", FILE_FIELDS)
            .build()
        return Request.Builder().url(url).header("Authorization", "Bearer $token").patch(text.toRequestBody(JSON)).build()
    }

    fun deleteRequest(token: String, fileId: String): Request =
        Request.Builder().url(fileUrl(FILES_URL, fileId).build()).header("Authorization", "Bearer $token").delete().build()

    /** The signed-in account's e-mail: `about.get` accepts the drive.appdata scope, no `email` scope needed. */
    fun aboutRequest(token: String): Request =
        get(token, ABOUT_URL.toHttpUrl().newBuilder().addQueryParameter("fields", "user(emailAddress)").build())

    fun parseAboutEmail(answer: HttpAnswer): String? {
        if (!answer.isSuccessful) return null
        val user = GoogleJson.parseObject(answer.body)?.get("user") as? JsonObject
        return GoogleJson.str(user, "emailAddress")?.takeIf { it.isNotBlank() }
    }

    fun parseList(answer: HttpAnswer): GoogleResult<List<DriveFile>> {
        if (!answer.isSuccessful) return failure(answer, "files.list")
        val files = GoogleJson.parseObject(answer.body)?.get("files") as? JsonArray
            ?: return GoogleResult.Err(GoogleFailure.SERVICE, "files.list: no files array")
        return GoogleResult.Ok(files.mapNotNull { (it as? JsonObject)?.let(::toFile) })
    }

    fun parseFile(answer: HttpAnswer, step: String): GoogleResult<DriveFile> {
        if (!answer.isSuccessful) return failure(answer, step)
        return GoogleJson.parseObject(answer.body)?.let(::toFile)?.let { GoogleResult.Ok(it) }
            ?: GoogleResult.Err(GoogleFailure.SERVICE, "$step: no id / version in the answer")
    }

    fun expectSuccess(answer: HttpAnswer, step: String): GoogleResult<HttpAnswer> =
        if (answer.isSuccessful) GoogleResult.Ok(answer) else failure(answer, step)

    /** Maps a Drive error answer (`{"error":{"code","errors":[{"reason"}]}}`) to a [GoogleFailure]. */
    fun failure(answer: HttpAnswer, step: String): GoogleResult.Err {
        val reasons = ((GoogleJson.parseObject(answer.body)?.get("error") as? JsonObject)?.get("errors") as? JsonArray)
            ?.mapNotNull { GoogleJson.str(it as? JsonObject, "reason") }
            .orEmpty()
        val failure = when {
            answer.code == 401 -> GoogleFailure.NEEDS_SIGN_IN
            answer.code == 403 && reasons.any { it in RETRY_REASONS } -> GoogleFailure.RETRY_LATER
            answer.code == 403 && reasons.any { it in SIGN_IN_REASONS } -> GoogleFailure.NEEDS_SIGN_IN
            answer.code == 404 -> GoogleFailure.NOT_FOUND
            answer.code == 412 -> GoogleFailure.CONFLICT
            answer.code == 429 || answer.code >= 500 -> GoogleFailure.RETRY_LATER
            else -> GoogleFailure.SERVICE
        }
        val detail = if (reasons.isEmpty()) "" else " (${reasons.joinToString()})"
        return GoogleResult.Err(failure, "$step: HTTP ${answer.code}$detail")
    }

    private fun toFile(obj: JsonObject): DriveFile? {
        val id = GoogleJson.str(obj, "id")?.takeIf { it.isNotEmpty() } ?: return null
        val version = GoogleJson.long(obj, "version") ?: return null
        return DriveFile(id, version, GoogleJson.str(obj, "modifiedTime"))
    }

    private fun fileUrl(base: String, fileId: String): HttpUrl.Builder =
        base.toHttpUrl().newBuilder().addPathSegment(fileId)

    private fun get(token: String, url: HttpUrl): Request =
        Request.Builder().url(url).header("Authorization", "Bearer $token").get().build()
}
