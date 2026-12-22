package com.replaybox.app.ui

import android.net.Uri
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The server-corrected time replaces NTP, only in a live manifest that gives no time. */
@RunWith(RobolectricTestRunner::class)
class LiveDashManifestParserTest {

    private fun utcTiming(type: String, timing: String = "") = parse(type, timing).utcTiming

    private fun parse(type: String, timing: String = "") = LiveDashManifestParser { 1_800_000_000_000L }.parse(
        Uri.parse("https://cdn.example/live.mpd"),
        """<?xml version="1.0" encoding="UTF-8"?>
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="$type" availabilityStartTime="2026-12-01T00:00:00Z"
             minBufferTime="PT2S" mediaPresentationDuration="PT60S" profiles="urn:mpeg:dash:profile:isoff-live:2011">
          $timing
          <Period id="1" start="PT0S"/>
        </MPD>""".byteInputStream(),
    )

    @Test
    fun `a live manifest without a time gets ours`() {
        val timing = utcTiming("dynamic")!!
        assertThat(timing.schemeIdUri).isEqualTo("urn:mpeg:dash:utc:direct:2014")
        assertThat(timing.value).isEqualTo("2027-01-15T08:00:00Z")
    }

    @Test
    fun `a manifest that gives its time keeps it`() {
        val own = """<UTCTiming schemeIdUri="urn:mpeg:dash:utc:http-iso:2014" value="https://time.example/"/>"""
        assertThat(utcTiming("dynamic", own)!!.value).isEqualTo("https://time.example/")
    }

    @Test
    fun `only a live manifest without a time is marked as such, and keeps the rest`() {
        val undated = parse("dynamic")
        assertThat(undated).isInstanceOf(UndatedDashManifest::class.java)
        assertThat(undated.dynamic).isTrue()
        assertThat(undated.minBufferTimeMs).isEqualTo(2_000)
        assertThat(undated.periodCount).isEqualTo(1)
        val own = "<UTCTiming schemeIdUri=\"urn:mpeg:dash:utc:direct:2014\" value=\"2026-12-22T00:00:00Z\"/>"
        assertThat(parse("dynamic", own)).isNotInstanceOf(UndatedDashManifest::class.java)
        assertThat(parse("static")).isNotInstanceOf(UndatedDashManifest::class.java)
    }

    @Test
    fun `a replay manifest is left alone`() {
        assertThat(utcTiming("static")).isNull()
    }
}
