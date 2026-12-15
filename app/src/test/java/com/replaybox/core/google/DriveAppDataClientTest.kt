package com.replaybox.core.google

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Drive REST v3 in `appDataFolder` (SPEC « Google (Synchro) »). Answers follow Google's
 * documented shapes, not yet measured: measure them at the first device sign-in.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriveAppDataClientTest {

    /** Hands out `token-1`, then `token-2` after a forced refresh; can be told to fail. */
    private class FakeTokens : AccessTokens {
        var issued = 1
        var forcedRefreshes = 0
        var failure: GoogleResult.Err? = null

        override suspend fun accessToken(forceRefresh: Boolean): GoogleResult<String> {
            failure?.let { return it }
            if (forceRefresh) {
                forcedRefreshes++
                issued++
            }
            return GoogleResult.Ok("token-$issued")
        }
    }

    private val http = FakeHttp()
    private val tokens = FakeTokens()
    private val drive = DriveAppDataClient(tokens, http.client)

    private fun failureOf(result: GoogleResult<*>) = (result as GoogleResult.Err).failure

    @Test
    fun `find lists the sync file in appDataFolder and keeps the oldest copy`() = runTest {
        http.enqueue(200, "google_drive_files_list.json")

        val result = drive.find()

        val sent = http.requests.single()
        assertThat(sent.method).isEqualTo("GET")
        assertThat(sent.authorization).isEqualTo("Bearer token-1")
        assertThat(sent.url.encodedPath).isEqualTo("/drive/v3/files")
        assertThat(sent.url.queryParameter("spaces")).isEqualTo("appDataFolder")
        assertThat(sent.url.queryParameter("q")).isEqualTo("name = 'replaybox-sync.json' and trashed = false")
        assertThat(sent.url.queryParameter("orderBy")).isEqualTo("createdTime")
        assertThat(sent.url.queryParameter("fields")).isEqualTo("files(id,name,version,modifiedTime,createdTime)")
        assertThat(result).isEqualTo(
            GoogleResult.Ok(DriveFile("FAKE-file-id-1", 7, "2026-12-15T18:04:11.532Z")),
        )
    }

    @Test
    fun `find answers null when there is no sync file yet`() = runTest {
        http.enqueue(200, "google_drive_files_list_empty.json")

        assertThat(drive.find()).isEqualTo(GoogleResult.Ok(null))
    }

    @Test
    fun `download reads the version first, then the content`() = runTest {
        http.enqueue(200, "google_drive_file.json")
        http.enqueueBody(200, """{"format":1}""")

        val result = drive.download("FAKE-file-id-1")

        val (meta, media) = http.requests
        assertThat(meta.url.encodedPath).isEqualTo("/drive/v3/files/FAKE-file-id-1")
        assertThat(meta.url.queryParameter("fields")).isEqualTo("id,name,version,modifiedTime")
        assertThat(media.url.encodedPath).isEqualTo("/drive/v3/files/FAKE-file-id-1")
        assertThat(media.url.queryParameter("alt")).isEqualTo("media")
        assertThat(result).isEqualTo(
            GoogleResult.Ok(DriveContent(DriveFile("FAKE-file-id-1", 8, "2026-12-15T18:10:00.000Z"), """{"format":1}""")),
        )
    }

    @Test
    fun `create uploads metadata and content as multipart into appDataFolder`() = runTest {
        http.enqueue(200, "google_drive_file.json")

        val result = drive.create("""{"format":1}""")

        val sent = http.requests.single()
        assertThat(sent.method).isEqualTo("POST")
        assertThat(sent.url.host).isEqualTo("www.googleapis.com")
        assertThat(sent.url.encodedPath).isEqualTo("/upload/drive/v3/files")
        assertThat(sent.url.queryParameter("uploadType")).isEqualTo("multipart")
        assertThat(sent.url.queryParameter("fields")).isEqualTo("id,name,version,modifiedTime")
        assertThat(sent.contentType).startsWith("multipart/related; boundary=")
        assertThat(sent.body).contains("""{"name":"replaybox-sync.json","parents":["appDataFolder"],"mimeType":"application/json"}""")
        assertThat(sent.body).contains("""{"format":1}""")
        assertThat(result).isEqualTo(GoogleResult.Ok(DriveFile("FAKE-file-id-1", 8, "2026-12-15T18:10:00.000Z")))
    }

    @Test
    fun `update uploads the content as media with PATCH`() = runTest {
        http.enqueue(200, "google_drive_file.json")

        val result = drive.update("FAKE-file-id-1", """{"format":1}""")

        val sent = http.requests.single()
        assertThat(sent.method).isEqualTo("PATCH")
        assertThat(sent.url.encodedPath).isEqualTo("/upload/drive/v3/files/FAKE-file-id-1")
        assertThat(sent.url.queryParameter("uploadType")).isEqualTo("media")
        assertThat(sent.contentType).startsWith("application/json")
        assertThat(sent.body).isEqualTo("""{"format":1}""")
        assertThat(result).isInstanceOf(GoogleResult.Ok::class.java)
    }

    @Test
    fun `conditional update writes when the version still matches`() = runTest {
        http.enqueue(200, "google_drive_file.json") // version 8
        http.enqueue(200, "google_drive_file.json")

        val result = drive.update("FAKE-file-id-1", "{}", expectedVersion = 8)

        assertThat(http.requests.map { it.method }).containsExactly("GET", "PATCH").inOrder()
        assertThat(result).isInstanceOf(GoogleResult.Ok::class.java)
    }

    @Test
    fun `conditional update refuses with CONFLICT when another device wrote meanwhile`() = runTest {
        http.enqueue(200, "google_drive_file.json") // version 8

        val result = drive.update("FAKE-file-id-1", "{}", expectedVersion = 7)

        assertThat(failureOf(result)).isEqualTo(GoogleFailure.CONFLICT)
        assertThat(http.requests.map { it.method }).containsExactly("GET")
    }

    @Test
    fun `clear deletes every copy of the sync file`() = runTest {
        http.enqueue(200, "google_drive_files_list.json")
        http.enqueueBody(204, "")
        http.enqueueBody(204, "")

        val result = drive.clear()

        assertThat(result).isEqualTo(GoogleResult.Ok(2))
        val deletes = http.requests.drop(1)
        assertThat(deletes.map { it.method }).containsExactly("DELETE", "DELETE")
        assertThat(deletes.map { it.url.encodedPath })
            .containsExactly("/drive/v3/files/FAKE-file-id-1", "/drive/v3/files/FAKE-file-id-2").inOrder()
    }

    @Test
    fun `clear ignores a copy already deleted by another device`() = runTest {
        http.enqueue(200, "google_drive_files_list.json")
        http.enqueue(404, "google_drive_error_not_found.json")
        http.enqueueBody(204, "")

        assertThat(drive.clear()).isEqualTo(GoogleResult.Ok(1))
    }

    @Test
    fun `a 401 refreshes the token once and retries`() = runTest {
        http.enqueue(401, "google_drive_error_auth.json")
        http.enqueue(200, "google_drive_files_list_empty.json")

        val result = drive.find()

        assertThat(result).isEqualTo(GoogleResult.Ok(null))
        assertThat(tokens.forcedRefreshes).isEqualTo(1)
        assertThat(http.requests.map { it.authorization }).containsExactly("Bearer token-1", "Bearer token-2").inOrder()
    }

    @Test
    fun `a second 401 needs a new sign-in`() = runTest {
        http.enqueue(401, "google_drive_error_auth.json")
        http.enqueue(401, "google_drive_error_auth.json")

        assertThat(failureOf(drive.find())).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
    }

    @Test
    fun `rate limit, storage quota, 429 and 5xx retry later`() = runTest {
        http.enqueue(403, "google_drive_error_rate_limit.json")
        http.enqueue(403, "google_drive_error_storage_quota.json")
        http.enqueueBody(429, "")
        http.enqueueBody(503, "")

        repeat(4) { assertThat(failureOf(drive.find())).isEqualTo(GoogleFailure.RETRY_LATER) }
    }

    @Test
    fun `a missing scope needs a new sign-in`() = runTest {
        http.enqueue(403, "google_drive_error_insufficient_scopes.json")

        assertThat(failureOf(drive.find())).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
    }

    @Test
    fun `a deleted file is NOT_FOUND, offline is OFFLINE, a token failure passes through`() = runTest {
        http.enqueue(404, "google_drive_error_not_found.json")
        assertThat(failureOf(drive.update("FAKE-file-id-1", "{}"))).isEqualTo(GoogleFailure.NOT_FOUND)

        http.enqueueOffline()
        assertThat(failureOf(drive.find())).isEqualTo(GoogleFailure.OFFLINE)

        tokens.failure = GoogleResult.Err(GoogleFailure.NEEDS_SIGN_IN, "signed out")
        assertThat(failureOf(drive.find())).isEqualTo(GoogleFailure.NEEDS_SIGN_IN)
    }

    @Test
    fun `error messages carry the step and status, never the token`() = runTest {
        http.enqueue(403, "google_drive_error_rate_limit.json")

        val err = drive.find() as GoogleResult.Err

        assertThat(err.message).contains("403")
        assertThat(err.message).contains("userRateLimitExceeded")
        assertThat(err.message).doesNotContain("token-1")
    }
}
