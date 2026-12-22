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
 * {channel, group, label, ok, checked, step, error, detail, checkedAt}: a `channel` and no `provider`, so that
 * healthcheck-status.js puts it in the `live` array and never among the Providers.
 *
 * Simulate a KO: HEALTHCHECK_SIMULATE_FAILURE=live-lci.
 */
@RunWith(Parameterized::class)
class NightlyLiveCheck(private val probe: LiveProbe) {

    @Test
    fun `Chaine answers in Direct`() {
        val simulate = System.getenv("HEALTHCHECK_SIMULATE_FAILURE").orEmpty().trim() == probe.id
        val result = runBlocking {
            try {
                val detail = probe.run(Steps(probe.id, simulate))
                println("[${probe.id}] OK — $detail")
                Result(detail = detail)
            } catch (skipped: NotChecked) {
                println("[${probe.id}] not checked — ${skipped.message}")
                Result(detail = skipped.message, checked = false)
            } catch (failure: StepFailed) {
                println("[${probe.id}] KO at ${failure.step} — ${failure.message}")
                Result(step = failure.step, error = failure.message)
            }
        }
        write(result)
        if (result.step != null) fail("${probe.label}: KO at step `${result.step}` — ${result.error}")
    }

    /** KO when it has a [step]; not [checked] when no breakdown was seen but nothing proved either. */
    private data class Result(
        val step: String? = null,
        val error: String? = null,
        val detail: String? = null,
        val checked: Boolean = true,
    )

    private fun write(result: Result) {
        val dir = File(System.getProperty("healthcheck.out") ?: "build/healthcheck").apply { mkdirs() }
        val json = buildJsonObject {
            put("channel", probe.channel.value)
            put("group", probe.group)
            put("label", probe.label)
            put("ok", result.step == null)
            put("checked", result.checked)
            put("step", result.step)
            put("error", result.error)
            put("detail", result.detail)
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
