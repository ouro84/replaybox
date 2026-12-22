package com.replaybox.healthcheck

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * One JUnit case per Chaîne in Direct ([LiveProbes]). Each writes `build/healthcheck/live-<channel>.json`
 * {channel, group, label, ok, step, error, detail, checkedAt}: a `channel` and no `provider`, so that
 * healthcheck-status.js puts it in the `live` array and never among the Providers.
 *
 * Simulate a KO: HEALTHCHECK_SIMULATE_FAILURE=live-lci.
 */
@RunWith(Parameterized::class)
class NightlyLiveCheck(private val probe: LiveProbe) {

    @Test
    fun `Chaine answers in Direct`() {
        val simulate = System.getenv("HEALTHCHECK_SIMULATE_FAILURE").orEmpty().trim() == probe.id
        var failure: StepFailed? = null
        val detail = runBlocking {
            try {
                probe.run(Steps(probe.id, simulate))
            } catch (failed: StepFailed) {
                failure = failed
                null
            }
        }
        val error = failure?.let { publicError(it.message) }
        println("[${probe.id}] " + (failure?.let { "KO at ${it.step} — $error" } ?: "OK — $detail"))
        write(failure?.step, error, detail)
        if (failure != null) fail("${probe.label}: KO at step `${failure?.step}` — $error")
    }

    private fun write(step: String?, error: String?, detail: String?) {
        val dir = File(System.getProperty("healthcheck.out") ?: "build/healthcheck").apply { mkdirs() }
        val json = buildJsonObject {
            put("channel", probe.channel.value)
            put("group", probe.group)
            put("label", probe.label)
            put("ok", step == null)
            put("step", step)
            put("error", error)
            put("detail", detail)
            put("checkedAt", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString())
        }
        File(dir, "${probe.id}.json").writeText(json.toString())
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun probes(): List<LiveProbe> = LiveProbes.all
    }
}
