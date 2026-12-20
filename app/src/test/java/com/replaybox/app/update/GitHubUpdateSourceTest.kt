package com.replaybox.app.update

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.IOException

/** Against a local MockWebServer (loopback only): the request it sends, the answers it reads. */
class GitHubUpdateSourceTest {

    private val server = MockWebServer()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.shutdown()

    private fun fixture(): String =
        javaClass.getResourceAsStream("/fixtures/github_release_tag_v1.1.1.json")!!.readBytes().decodeToString()

    @Test
    fun `reads the release at its url with GitHub's headers`() {
        runBlocking {
            server.enqueue(MockResponse().setBody(fixture()))
            val url = server.url("/repos/ouro84/replaybox/releases/tags/v1.1.1").toString()
            val json = GitHubUpdateSource(userAgent = "Replaybox/test", releaseUrl = url).latestRelease()!!
            assertThat(GitHubReleaseParser.parse(json)!!.version).isEqualTo(AppVersion(1, 1, 1))
            val request = server.takeRequest()
            assertThat(request.path).isEqualTo("/repos/ouro84/replaybox/releases/tags/v1.1.1")
            assertThat(request.getHeader("Accept")).isEqualTo("application/vnd.github+json")
            assertThat(request.getHeader("User-Agent")).isEqualTo("Replaybox/test")
        }
    }

    @Test
    fun `an unknown tag (404) is nothing published`() {
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(404))
            val source = GitHubUpdateSource(userAgent = "Replaybox/test", releaseUrl = server.url("/tags/v9.9.9").toString())
            assertThat(source.latestRelease()).isNull()
        }
    }

    @Test(expected = IOException::class)
    fun `another error fails the check`() {
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(500))
            GitHubUpdateSource(userAgent = "Replaybox/test", releaseUrl = server.url("/latest").toString()).latestRelease()
        }
    }
}
