package com.replaybox.app.update

import com.google.common.truth.Truth.assertThat
import com.replaybox.core.handoff.HandoffPackages
import org.junit.Test

class ApkCheckTest {

    @Test
    fun `the new package's updater takes only the new package`() {
        val self = HandoffPackages.NEW
        assertThat(ApkCheck.selfUpdate(ApkInfo(HandoffPackages.NEW, "1.1.3"), self)).isTrue()
        // An emergency com.replaybox release published as the latest: never offered here.
        assertThat(ApkCheck.selfUpdate(ApkInfo(HandoffPackages.OLD, "1.1.2"), self)).isFalse()
        assertThat(ApkCheck.selfUpdate(ApkInfo("org.example.other", "9.9.9"), self)).isFalse()
        assertThat(ApkCheck.selfUpdate(null, self)).isFalse()
    }

    @Test
    fun `com_replaybox's updater takes itself and the new package (how its users move)`() {
        val self = HandoffPackages.OLD
        assertThat(ApkCheck.selfUpdate(ApkInfo(HandoffPackages.OLD, "1.1.2"), self)).isTrue()
        assertThat(ApkCheck.selfUpdate(ApkInfo(HandoffPackages.NEW, "1.1.2"), self)).isTrue()
        assertThat(ApkCheck.selfUpdate(ApkInfo("org.example.other", "1.0.0"), self)).isFalse()
    }

    @Test
    fun `the old-app updater takes com_replaybox 1_1_1 or newer only`() {
        assertThat(ApkCheck.oldAppUpdate(ApkInfo(HandoffPackages.OLD, "1.1.1"))).isTrue()
        assertThat(ApkCheck.oldAppUpdate(ApkInfo(HandoffPackages.OLD, "1.1.2"))).isTrue()
        assertThat(ApkCheck.oldAppUpdate(ApkInfo(HandoffPackages.OLD, "1.1.0"))).isFalse()
        assertThat(ApkCheck.oldAppUpdate(ApkInfo(HandoffPackages.OLD, null))).isFalse()
        assertThat(ApkCheck.oldAppUpdate(ApkInfo(HandoffPackages.OLD, "1.1.1-dev"))).isFalse()
        assertThat(ApkCheck.oldAppUpdate(ApkInfo(HandoffPackages.NEW, "1.1.2"))).isFalse()
        assertThat(ApkCheck.oldAppUpdate(null)).isFalse()
    }
}
