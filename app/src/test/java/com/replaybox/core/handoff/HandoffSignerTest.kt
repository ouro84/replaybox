package com.replaybox.core.handoff

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HandoffSignerTest {

    @Test
    fun `from API 28 the release certificate is required on top of matching signatures`() {
        // The lineage makes an APK signed with the debug key alone match: the release cert refuses it.
        assertThat(HandoffSigner.trusted(28, hasReleaseCert = { false }, signaturesMatch = { true })).isFalse()
        assertThat(HandoffSigner.trusted(34, hasReleaseCert = { true }, signaturesMatch = { false })).isFalse()
        assertThat(HandoffSigner.trusted(34, hasReleaseCert = { true }, signaturesMatch = { true })).isTrue()
    }

    @Test
    fun `before API 28 matching signatures decide, without lineage`() {
        assertThat(HandoffSigner.trusted(27, hasReleaseCert = { error("no lineage before 28") }, signaturesMatch = { true })).isTrue()
        assertThat(HandoffSigner.trusted(26, hasReleaseCert = { true }, signaturesMatch = { false })).isFalse()
    }

    @Test
    fun `the release certificate digest is the kit's SHA-256`() {
        val digest = HandoffSigner.releaseCertDigest()

        assertThat(digest).hasLength(32)
        assertThat(digest.joinToString("") { "%02x".format(it) }).isEqualTo(HandoffSigner.RELEASE_CERT_SHA256)
        assertThat(digest[0]).isEqualTo(0xb8.toByte())
    }
}

class HandoffNoticeTest {

    @Test
    fun `done while com_replaybox is installed, nothing once it is gone`() {
        assertThat(HandoffNotice.of(importedAt = 5, pending = true, oldInstalled = true) { true }).isEqualTo(HandoffNotice.DONE)
        assertThat(HandoffNotice.of(importedAt = 5, pending = true, oldInstalled = false) { true }).isNull()
    }

    @Test
    fun `an owed import with a com_replaybox without the export asks to update it`() {
        assertThat(HandoffNotice.of(importedAt = null, pending = true, oldInstalled = true) { false }).isEqualTo(HandoffNotice.UPDATE_OLD)
        assertThat(HandoffNotice.of(importedAt = null, pending = true, oldInstalled = true) { true }).isNull()
        assertThat(HandoffNotice.of(importedAt = null, pending = false, oldInstalled = true) { false }).isNull()
    }
}
