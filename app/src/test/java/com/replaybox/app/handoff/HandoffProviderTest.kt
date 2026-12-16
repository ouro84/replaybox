package com.replaybox.app.handoff

import android.content.pm.ProviderInfo
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.handoff.HandoffAccess
import com.replaybox.core.handoff.HandoffPackages
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowBinder

/**
 * The export side refuses every caller but the new package signed like com.replaybox, on top of
 * the manifest's signature permission.
 */
@RunWith(AndroidJUnit4::class)
class HandoffProviderTest {

    private val uri = Uri.parse("content://${HandoffPackages.AUTHORITY}/${HandoffPackages.PATH}")
    private var exported = 0

    private fun provider(): HandoffProvider =
        Robolectric.buildContentProvider(HandoffProvider::class.java)
            .create(ProviderInfo().apply { authority = HandoffPackages.AUTHORITY })
            .get()
            .apply { exporter = { exported++; error("the payload must not be built for this caller") } }

    private fun callAs(uid: Int, vararg packages: String) {
        ShadowBinder.setCallingUid(uid)
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>().packageManager)
            .setPackagesForUid(uid, *packages)
    }

    @Test
    fun `the build under test is com_replaybox`() {
        assertThat(ApplicationProvider.getApplicationContext<android.app.Application>().packageName).isEqualTo(HandoffPackages.OLD)
    }

    @Test
    fun `a caller other than the new package is refused`() {
        callAs(10_123, "com.example.other")

        assertThrows(SecurityException::class.java) { provider().openFile(uri, "r") }
        assertThat(exported).isEqualTo(0)
    }

    @Test
    fun `a caller sharing its uid with another package is refused`() {
        callAs(10_124, HandoffPackages.NEW, "com.example.other")

        assertThrows(SecurityException::class.java) { provider().openFile(uri, "r") }
        assertThat(exported).isEqualTo(0)
    }

    @Test
    fun `an unknown caller is refused`() {
        ShadowBinder.setCallingUid(10_125)

        assertThrows(SecurityException::class.java) { provider().openFile(uri, "r") }
        assertThat(exported).isEqualTo(0)
    }

    @Test
    fun `nothing can be written`() {
        assertThrows(UnsupportedOperationException::class.java) { provider().insert(uri, null) }
        assertThrows(UnsupportedOperationException::class.java) { provider().delete(uri, null, null) }
        assertThrows(UnsupportedOperationException::class.java) { provider().update(uri, null, null, null) }
    }

    @Test
    fun `access needs com_replaybox, exactly the new package and the same signer`() {
        val new = arrayOf(HandoffPackages.NEW)
        assertThat(HandoffAccess.allowed(HandoffPackages.OLD, new, sameSigner = true)).isTrue()
        assertThat(HandoffAccess.allowed(HandoffPackages.OLD, new, sameSigner = false)).isFalse()
        assertThat(HandoffAccess.allowed(HandoffPackages.NEW, new, sameSigner = true)).isFalse()
        assertThat(HandoffAccess.allowed(HandoffPackages.OLD, arrayOf("com.example.other"), sameSigner = true)).isFalse()
        assertThat(HandoffAccess.allowed(HandoffPackages.OLD, arrayOf(HandoffPackages.NEW, "com.example.other"), sameSigner = true)).isFalse()
        assertThat(HandoffAccess.allowed(HandoffPackages.OLD, emptyArray(), sameSigner = true)).isFalse()
        assertThat(HandoffAccess.allowed(HandoffPackages.OLD, null, sameSigner = true)).isFalse()
    }
}
