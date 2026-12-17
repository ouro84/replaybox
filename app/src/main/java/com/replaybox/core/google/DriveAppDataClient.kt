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

/** An OAuth access token. [toString] never shows it. */
data class AccessToken(val value: String) {
    override fun toString(): String = "AccessToken(<redacted>)"
}

/** Hands out a valid access token; [GoogleAccount] in the app, a fake in tests. */
interface AccessTokens {
    /**
     * A valid token. [refusedToken]: Google answered 401 to that token, get a newer one. When another
     * caller already replaced it, the newer cached token comes back without a second refresh.
     */
    suspend fun accessToken(refusedToken: AccessToken? = null): GoogleResult<AccessToken>

    /**
     * Google refused the grant itself (401 after a refresh, or a 403 for a missing scope): show
     * « reconnect ». Only the state changes; the stored grant is kept until the user signs in again.
     */
    suspend fun markNeedsSignIn(reason: String)
}

/**
 * The sync file in Drive. [version] is Drive's « monotonically increasing version number » of the
 * file: it changes on every write, from any device. [modifiedTime] is RFC 3339, for display.
 */
data class DriveFile(val id: String, val version: Long, val modifiedTime: String?)

/** A downloaded sync file: its [file] metadata (read before the content) and its [text]. [toString] hides the text. */
data class DriveContent(val file: DriveFile, val text: String) {
    override fun toString(): String = "DriveContent(file=$file, text=${text.length} chars)"
}

/**
 * The Synchro's single file in the user's Drive `appDataFolder` (ADR 0003), over Drive REST v3 —
 * no Google client library. Every call carries a Bearer token from [tokens]; a 401 asks for a newer
 * token once and retries. Shapes follow Google's documentation, to measure at the first device sign-in
 * (SPEC « Google (Synchro) »). The content is opaque text here: the format belongs to `core.sync`.
 */
class DriveAppDataClient(
    private val tokens: AccessTokens,
    private val http: OkHttpClient = defaultGoogleHttpClient(),
    private val fileName: String = SYNC_FILE_NAME,
    /**
     * Monotonic milliseconds: how long ago the last `Date` header was read. The app passes
     * `SystemClock.elapsedRealtime`, which runs on in deep sleep (`System.nanoTime` doesn't).
     */
    private val monotonic: () -> Long = ::monotonicMillis,
) : SyncDrive {

    /** The `Date` header of the last Drive answer that had one, and the monotonic time it was read. */
    private class ServerDate(val serverMs: Long, val readAtMs: Long)

    @Volatile
    private var lastDate: ServerDate? = null

    /**
     * Google's time now, from the `Date` header of the last Drive answer plus the time elapsed since
     * (second precision); null before any answer. The Sync checks this device's clock against it.
     */
    override fun serverTime(): Long? = lastDate?.let { date ->
        val elapsed = monotonic() - date.readAtMs
        // A Sync reads Drive right before it merges: an old date only means a clock that stopped.
        (date.serverMs + elapsed).takeIf { elapsed in 0..MAX_DATE_AGE_MS }
    }

    /**
     * The sync file, or null when no device has written one yet. Two devices can each create a copy at
     * the same time: the oldest (`createdTime`) is the sync file, every device picks the same one, and
     * [create] / [clear] remove the others.
     */
    override suspend fun find(): GoogleResult<DriveFile?> = listAll().map { files -> files.firstOrNull() }

    /**
     * Downloads [fileId]: metadata first, then content. A write landing in between leaves [DriveContent.file]
     * with an older version than the text, so a conditional [update] refuses and the caller merges again:
     * the safe direction.
     */
    override suspend fun download(fileId: String): GoogleResult<DriveContent> =
        metadata(fileId).andThen { file ->
            authorized("files.get media") { DriveApi.mediaRequest(it, fileId) }
                .andThen { answer -> DriveApi.expectSuccess(answer, "files.get media") }
                .map { answer -> DriveContent(file, answer.body) }
        }

    /**
     * Creates the sync file in `appDataFolder` with [text] (multipart upload), to call when [find] found
     * none. Then lists the copies: if another device created one first (an older copy exists), deletes
     * this one and answers [GoogleFailure.CONFLICT] — download the oldest ([find]), merge, [update] it.
     * If that check can't run (offline right after the upload), answers the new file: the next [find]
     * still settles on the oldest copy and [clear] removes the extra one.
     */
    override suspend fun create(text: String): GoogleResult<DriveFile> {
        val created = when (
            val sent = authorized("files.create") { DriveApi.createRequest(it, fileName, text) }
                .andThen { DriveApi.parseFile(it, "files.create") }
        ) {
            is GoogleResult.Err -> return sent
            is GoogleResult.Ok -> sent.value
        }
        val oldest = (listAll() as? GoogleResult.Ok)?.value?.firstOrNull()
        if (oldest == null || oldest.id == created.id) return GoogleResult.Ok(created)
        authorized("files.delete") { DriveApi.deleteRequest(it, created.id) }
        return GoogleResult.Err(GoogleFailure.CONFLICT, "files.create: another device created the sync file first")
    }

    /**
     * Replaces the content of [fileId] with [text] (media upload). With [expectedVersion], first checks
     * that the file is still at that version and answers [GoogleFailure.CONFLICT] otherwise. Drive v3
     * has no write precondition (no If-Match on files.update): this check-then-write narrows the race
     * to the time between the two calls, it does not close it.
     */
    override suspend fun update(fileId: String, text: String, expectedVersion: Long?): GoogleResult<DriveFile> {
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
    override suspend fun clear(): GoogleResult<Int> {
        val files = when (val listed = listAll()) {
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

    /** Every copy of the sync file, oldest first, following `nextPageToken`. */
    private suspend fun listAll(): GoogleResult<List<DriveFile>> {
        val files = mutableListOf<DriveFile>()
        var pageToken: String? = null
        repeat(MAX_PAGES) {
            val page = when (
                val listed = authorized("files.list") { DriveApi.listRequest(it, fileName, pageToken) }
                    .andThen(DriveApi::parseList)
            ) {
                is GoogleResult.Err -> return listed
                is GoogleResult.Ok -> listed.value
            }
            files += page.files
            pageToken = page.nextPageToken ?: return GoogleResult.Ok(files)
        }
        return GoogleResult.Ok(files)
    }

    private suspend fun metadata(fileId: String): GoogleResult<DriveFile> =
        authorized("files.get") { DriveApi.metadataRequest(it, fileId) }
            .andThen { DriveApi.parseFile(it, "files.get") }

    /**
     * Sends [build] with a token. A 401 hands the refused token back for a newer one and retries once;
     * a second 401, or a 403 for a missing scope, marks the account as needing a new sign-in.
     */
    private suspend fun authorized(step: String, build: (AccessToken) -> Request): GoogleResult<HttpAnswer> {
        var refused: AccessToken? = null
        repeat(2) {
            val token = when (val t = tokens.accessToken(refused)) {
                is GoogleResult.Err -> return t
                is GoogleResult.Ok -> t.value
            }
            val answer = when (val sent = http.send(build(token), step)) {
                is GoogleResult.Err -> return sent
                is GoogleResult.Ok -> sent.value
            }
            answer.date?.let { lastDate = ServerDate(it, monotonic()) }
            if (answer.code != 401) {
                if (DriveApi.isGrantRefused(answer)) tokens.markNeedsSignIn("$step: HTTP ${answer.code}")
                return GoogleResult.Ok(answer)
            }
            refused = token
        }
        val message = "$step: HTTP 401 after a token refresh"
        tokens.markNeedsSignIn(message)
        return GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, message)
    }

    companion object {
        /** A `Date` header older than this is not extrapolated: [serverTime] answers null. */
        const val MAX_DATE_AGE_MS = 10 * 60_000L

        /** Name of the Synchro's single file in `appDataFolder`. */
        const val SYNC_FILE_NAME = "replaybox-sync.json"

        /** Pages of [DriveApi.PAGE_SIZE] copies read at most (duplicates are rare: one per racing device). */
        private const val MAX_PAGES = 10
    }
}

/**
 * The Synchro's file in Drive as the sync orchestration sees it: [DriveAppDataClient] in the app, a
 * fake in tests. Same contracts as the client's methods.
 */
interface SyncDrive {
    suspend fun find(): GoogleResult<DriveFile?>
    suspend fun download(fileId: String): GoogleResult<DriveContent>
    suspend fun create(text: String): GoogleResult<DriveFile>
    suspend fun update(fileId: String, text: String, expectedVersion: Long? = null): GoogleResult<DriveFile>
    suspend fun clear(): GoogleResult<Int>

    /** Google's time now (epoch ms) when an answer told it, else null. */
    fun serverTime(): Long?
}

/** A page of `files.list`. */
internal data class DriveFilePage(val files: List<DriveFile>, val nextPageToken: String?)

/** Pure request builders and parsers of Drive REST v3 (SPEC « Google (Synchro) »). */
internal object DriveApi {
    const val FILES_URL = "https://www.googleapis.com/drive/v3/files"
    const val UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"
    const val ABOUT_URL = "https://www.googleapis.com/drive/v3/about"
    const val APP_DATA_FOLDER = "appDataFolder"
    const val FILE_FIELDS = "id,name,version,modifiedTime"
    const val LIST_FIELDS = "nextPageToken,files(id,name,version,modifiedTime,createdTime)"
    const val PAGE_SIZE = 100

    private val JSON = "application/json; charset=UTF-8".toMediaType()

    /** Reasons of a 403 that mean « later »: rate limits and daily quotas. */
    private val RETRY_REASONS = setOf(
        "userRateLimitExceeded", "rateLimitExceeded", "dailyLimitExceeded", "quotaExceeded",
        "sharingRateLimitExceeded", "backendError",
    )

    /** Reasons of a 403 that mean the grant no longer covers the call. */
    private val SIGN_IN_REASONS = setOf("insufficientPermissions", "authError")

    private const val DRIVE_FULL_REASON = "storageQuotaExceeded"

    /** Reasons of a 403 that mean the Cloud project isn't set up: the Drive API is off. */
    private val SETUP_REASONS = setOf("accessNotConfigured", "SERVICE_DISABLED")

    fun listRequest(token: AccessToken, fileName: String, pageToken: String? = null): Request = get(
        token,
        FILES_URL.toHttpUrl().newBuilder()
            .addQueryParameter("spaces", APP_DATA_FOLDER)
            .addQueryParameter("q", "name = '${fileName.replace("'", "\\'")}' and trashed = false")
            .addQueryParameter("orderBy", "createdTime")
            .addQueryParameter("fields", LIST_FIELDS)
            .addQueryParameter("pageSize", PAGE_SIZE.toString())
            .apply { if (pageToken != null) addQueryParameter("pageToken", pageToken) }
            .build(),
    )

    fun metadataRequest(token: AccessToken, fileId: String): Request =
        get(token, fileUrl(FILES_URL, fileId).addQueryParameter("fields", FILE_FIELDS).build())

    fun mediaRequest(token: AccessToken, fileId: String): Request =
        get(token, fileUrl(FILES_URL, fileId).addQueryParameter("alt", "media").build())

    fun createRequest(token: AccessToken, fileName: String, text: String): Request {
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
        return authorizedBuilder(token).url(url).post(body).build()
    }

    fun updateRequest(token: AccessToken, fileId: String, text: String): Request {
        val url = fileUrl(UPLOAD_URL, fileId)
            .addQueryParameter("uploadType", "media")
            .addQueryParameter("fields", FILE_FIELDS)
            .build()
        return authorizedBuilder(token).url(url).patch(text.toRequestBody(JSON)).build()
    }

    fun deleteRequest(token: AccessToken, fileId: String): Request =
        authorizedBuilder(token).url(fileUrl(FILES_URL, fileId).build()).delete().build()

    /** The signed-in account's e-mail: `about.get` accepts the drive.appdata scope, no `email` scope needed. */
    fun aboutRequest(token: AccessToken): Request =
        get(token, ABOUT_URL.toHttpUrl().newBuilder().addQueryParameter("fields", "user(emailAddress)").build())

    fun parseAboutEmail(answer: HttpAnswer): String? {
        if (!answer.isSuccessful) return null
        val user = GoogleJson.parseObject(answer.body)?.get("user") as? JsonObject
        return GoogleJson.str(user, "emailAddress")?.takeIf { it.isNotBlank() }
    }

    fun parseList(answer: HttpAnswer): GoogleResult<DriveFilePage> {
        if (!answer.isSuccessful) return failure(answer, "files.list")
        val root = GoogleJson.parseObject(answer.body)
        val files = root?.get("files") as? JsonArray
            ?: return GoogleResult.Err(GoogleFailure.SERVICE, "files.list: no files array")
        return GoogleResult.Ok(
            DriveFilePage(
                files.mapNotNull { (it as? JsonObject)?.let(::toFile) },
                GoogleJson.str(root, "nextPageToken")?.takeIf { it.isNotEmpty() },
            ),
        )
    }

    fun parseFile(answer: HttpAnswer, step: String): GoogleResult<DriveFile> {
        if (!answer.isSuccessful) return failure(answer, step)
        return GoogleJson.parseObject(answer.body)?.let(::toFile)?.let { GoogleResult.Ok(it) }
            ?: GoogleResult.Err(GoogleFailure.SERVICE, "$step: no id / version in the answer")
    }

    fun expectSuccess(answer: HttpAnswer, step: String): GoogleResult<HttpAnswer> =
        if (answer.isSuccessful) GoogleResult.Ok(answer) else failure(answer, step)

    /** A 403 saying the grant no longer covers the call (scope withdrawn, auth error). */
    fun isGrantRefused(answer: HttpAnswer): Boolean = answer.code == 403 && reasons(answer).any { it in SIGN_IN_REASONS }

    /** Maps a Drive error answer (`{"error":{"code","errors":[{"reason"}]}}`) to a [GoogleFailure]. */
    fun failure(answer: HttpAnswer, step: String): GoogleResult.Err {
        val reasons = reasons(answer)
        val failure = when {
            answer.code == 401 -> GoogleFailure.NEEDS_SIGN_IN
            answer.code == 403 && DRIVE_FULL_REASON in reasons -> GoogleFailure.DRIVE_FULL
            answer.code == 403 && reasons.any { it in SETUP_REASONS } -> GoogleFailure.SETUP
            answer.code == 403 && reasons.any { it in RETRY_REASONS } -> GoogleFailure.RETRY_LATER
            answer.code == 403 && reasons.any { it in SIGN_IN_REASONS } -> GoogleFailure.NEEDS_SIGN_IN
            answer.code == 404 -> GoogleFailure.NOT_FOUND
            answer.code == 412 -> GoogleFailure.CONFLICT
            answer.code == 408 || answer.code == 429 || answer.code >= 500 -> GoogleFailure.RETRY_LATER
            else -> GoogleFailure.SERVICE
        }
        val detail = if (reasons.isEmpty()) "" else " (${reasons.joinToString()})"
        return GoogleResult.Err(failure, "$step: HTTP ${answer.code}$detail")
    }

    /** `error.errors[].reason`, plus `error.details[].reason` (an `ErrorInfo`, e.g. `SERVICE_DISABLED`). */
    private fun reasons(answer: HttpAnswer): List<String> {
        val error = GoogleJson.parseObject(answer.body)?.get("error") as? JsonObject ?: return emptyList()
        fun of(key: String) = (error[key] as? JsonArray)?.mapNotNull { GoogleJson.str(it as? JsonObject, "reason") }.orEmpty()
        return of("errors") + of("details")
    }

    private fun toFile(obj: JsonObject): DriveFile? {
        val id = GoogleJson.str(obj, "id")?.takeIf { it.isNotEmpty() } ?: return null
        val version = GoogleJson.long(obj, "version") ?: return null
        return DriveFile(id, version, GoogleJson.str(obj, "modifiedTime"))
    }

    private fun fileUrl(base: String, fileId: String): HttpUrl.Builder =
        base.toHttpUrl().newBuilder().addPathSegment(fileId)

    private fun authorizedBuilder(token: AccessToken): Request.Builder =
        Request.Builder().header("Authorization", "Bearer ${token.value}")

    private fun get(token: AccessToken, url: HttpUrl): Request = authorizedBuilder(token).url(url).get().build()
}
