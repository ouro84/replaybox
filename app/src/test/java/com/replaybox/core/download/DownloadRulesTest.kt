package com.replaybox.core.download

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DownloadRulesTest {
    private val path = "ftv/b/8e/x_TA.ism/video-720/seg-12.m4s"

    @Test fun `an address signed again keeps its key`() {
        val first = DownloadKeys.of("ftv::ab", "https://cloudreplay.ftven.fr/ZXhwPTE3OTg/$path?hdnea=exp=1")
        val second = DownloadKeys.of("ftv::ab", "https://cloudreplay.ftven.fr/ZXhwPTE4MDA/$path?hdnea=exp=2")
        assertThat(second).isEqualTo(first)
        assertThat(first).isEqualTo("ftv::ab|/$path")
    }

    @Test fun `every server of France TV signs in its path`() {
        val signed = Regex("https://[^\"]+").find(javaClass.getResource("/fixtures/ftv_hdfauth_capitaine_marleau_s1e7.json")!!.readText())!!.value
        assertThat(DownloadKeys.of("ftv::ab", signed)).startsWith("ftv::ab|/ftv/a/af/")
        assertThat(DownloadKeys.of("ftv::ab", signed.replace(Regex("fr/[^/]+/ftv"), "fr/ftv"))).isEqualTo(DownloadKeys.of("ftv::ab", signed))
    }

    @Test fun `another server of M6+ keeps the key`() {
        assertThat(DownloadKeys.of("m6:x:1", "https://th2-edge-02.cdn.bedrock.tech/a/b.dash"))
            .isEqualTo(DownloadKeys.of("m6:x:1", "https://th2-edge-07.cdn.bedrock.tech/a/b.dash?token=t"))
    }

    @Test fun `two segments have two keys`() {
        assertThat(DownloadKeys.of("ftv::ab", "https://h/a/seg-1.m4s")).isNotEqualTo(DownloadKeys.of("ftv::ab", "https://h/a/seg-2.m4s"))
    }

    @Test fun `a path that only looks signed is left whole`() {
        assertThat(DownloadKeys.of("arte:1", "https://arte-cmafhls.akamaized.net/am/ftv/1.mp4")).isEqualTo("arte:1|/am/ftv/1.mp4")
    }

    @Test fun `a key belongs to its Episode only`() {
        val key = DownloadKeys.of("ftv::abc", "https://h/a.m4s")
        assertThat(DownloadKeys.belongsTo(key, "ftv::abc")).isTrue()
        assertThat(DownloadKeys.belongsTo(key, "ftv::ab")).isFalse()
    }

    @Test fun `one hour weighs what was measured`() {
        assertThat(DownloadSizes.estimate("ftv::ab", 3600)).isEqualTo(450_000_000L)
        assertThat(DownloadSizes.estimate("koh-lanta::x", 3600)).isEqualTo(500_000_000L)
        assertThat(DownloadSizes.estimate("arte:1", 3600)).isEqualTo(600_000_000L)
        assertThat(DownloadSizes.estimate("m6:m6replay:clip_1", 3600)).isEqualTo(1_300_000_000L)
    }

    @Test fun `no download for an Épisode of TV5MONDE+`() {
        assertThat(DownloadOffer.allows("tv5:107570329_74079A")).isFalse()
        for (id in listOf("ftv::ab", "koh-lanta::x", "arte:1", "m6:m6replay:clip_1")) assertThat(DownloadOffer.allows(id)).isTrue()
    }

    @Test fun `no length, no estimate`() {
        assertThat(DownloadSizes.estimate("ftv::ab", null)).isNull()
        assertThat(DownloadSizes.estimate("ftv::ab", 0)).isNull()
    }

    @Test fun `RMC+ offers no download yet`() {
        assertThat(DownloadOffer.allows("rmc:80049")).isFalse()
        for (id in listOf("ftv::ab", "m6:m6replay:clip_1", "arte:1", "13847129")) assertThat(DownloadOffer.allows(id)).isTrue()
    }

    @Test fun `500 MB stay free`() {
        assertThat(DownloadSpace.fits(needed = 100, free = 500_000_100)).isTrue()
        assertThat(DownloadSpace.fits(needed = 101, free = 500_000_100)).isFalse()
    }
}
