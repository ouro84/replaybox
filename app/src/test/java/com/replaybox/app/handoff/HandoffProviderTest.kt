package com.replaybox.app.handoff

import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.content.pm.ProviderInfo
import com.replaybox.app.update.UpdateInstaller
import com.replaybox.core.handoff.FakeCredentials
import com.replaybox.core.handoff.FakeDeviceStore
import com.replaybox.core.handoff.HandoffCodec
import com.replaybox.core.handoff.HandoffDevice
import com.replaybox.core.handoff.HandoffExport
import com.replaybox.core.sync.FakeSyncStore
import com.replaybox.core.sync.SyncDocument
import com.replaybox.core.sync.SyncProfile
import com.replaybox.core.handoff.HandoffPayload
import com.replaybox.core.sync.SyncCodec
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.IOException
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.handoff.HandoffAccess
import com.replaybox.core.handoff.HandoffPackages
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowBinder

/**
 * The export side refuses every caller but the new package signed like com.replaybox, on top of
 * the manifest's signature permission. Robolectric runs as the package under build: the new one by
 * default, com.replaybox with -Preplaybox.applicationId=com.replaybox. The provider tests set the
 * provider's own package to com.replaybox so they run in both builds; only the manifest tests are
 * tied to one package's build.
 */
@RunWith(AndroidJUnit4::class)
class HandoffProviderTest {

    private val uri = Uri.parse("content://${HandoffPackages.AUTHORITY}/${HandoffPackages.PATH}")
    private var exported = 0

    private fun provider(): HandoffProvider =
        Robolectric.buildContentProvider(HandoffProvider::class.java)
            .create(ProviderInfo().apply { authority = HandoffPackages.AUTHORITY })
            .get()
            .apply {
                selfPackage = { HandoffPackages.OLD }
                exporter = { exported++; error("the payload must not be built for this caller") }
            }

    private fun callAs(uid: Int, vararg packages: String) {
        ShadowBinder.setCallingUid(uid)
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>().packageManager)
            .setPackagesForUid(uid, *packages)
    }

    private val selfPackage: String
        get() = ApplicationProvider.getApplicationContext<android.app.Application>().packageName

    private fun assumeOld() = assumeTrue("com.replaybox build only", selfPackage == HandoffPackages.OLD)

    private fun assumeNew() = assumeTrue("new package build only", selfPackage == HandoffPackages.NEW)

    @Test
    fun `the build under test is one of the two packages`() {
        assertThat(selfPackage).isAnyOf(HandoffPackages.OLD, HandoffPackages.NEW)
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
        assertThat(HandoffAccess.allowed(HandoffPackages.OLD, new, sameSigner = { true })).isTrue()
        assertThat(HandoffAccess.allowed(HandoffPackages.OLD, new, sameSigner = { false })).isFalse()
        assertThat(HandoffAccess.allowed(HandoffPackages.NEW, new, sameSigner = { true })).isFalse()
        assertThat(HandoffAccess.allowed(HandoffPackages.OLD, arrayOf("com.example.other"), sameSigner = { true })).isFalse()
        assertThat(HandoffAccess.allowed(HandoffPackages.OLD, arrayOf(HandoffPackages.NEW, "com.example.other"), sameSigner = { true })).isFalse()
        assertThat(HandoffAccess.allowed(HandoffPackages.OLD, emptyArray(), sameSigner = { true })).isFalse()
        assertThat(HandoffAccess.allowed(HandoffPackages.OLD, null, sameSigner = { true })).isFalse()
    }

    @Test
    fun `the signer is asked only for the new package`() {
        var asked = 0
        HandoffAccess.allowed(HandoffPackages.OLD, arrayOf("com.example.other"), sameSigner = { asked++; true })
        assertThat(asked).isEqualTo(0)
    }

    private val household = SyncDocument(profiles = listOf(SyncProfile("zoe", "Zoé", 3, createdAt = 20, updatedAt = 30)))

    @Test
    fun `the new package signed with the release key reaches the export`() {
        var built = 0
        val export = HandoffExport(FakeSyncStore(household), FakeDeviceStore(), emptyMap())
        callAs(10_200, HandoffPackages.NEW)
        val allowed = provider().apply {
            exporter = { built++; export }
            callerTrusted = { it == 10_200 }
        }

        allowed.openFile(uri, "r").close()

        assertThat(built).isEqualTo(1)
    }

    @Test
    fun `a provider outside com_replaybox refuses even the trusted new package`() {
        callAs(10_202, HandoffPackages.NEW)
        val provider = provider().apply {
            selfPackage = { HandoffPackages.NEW }
            callerTrusted = { true }
        }

        assertThrows(SecurityException::class.java) { provider.openFile(uri, "r") }
        assertThat(exported).isEqualTo(0)
    }

    // The pipe's two ends, as serve() drives them. Robolectric 4.10 shadows a pipe as a temporary
    // file that carries no bytes between the two ends, so the real pipe is checked on the emulator.
    private class PipeEnd {
        val bytes = ByteArrayOutputStream()
        var closed = false
        var error: String? = null
    }

    private fun serve(payload: suspend () -> HandoffPayload, end: PipeEnd, out: OutputStream = end.bytes) =
        HandoffProvider.serve(payload, out, close = { end.closed = true }, closeWithError = { end.error = it }, log = {})

    @Test
    fun `serve writes the whole payload, then closes normally`() {
        val export = HandoffExport(FakeSyncStore(household), FakeDeviceStore(HandoffDevice(currentProfileId = "zoe")), mapOf("tf1" to FakeCredentials("a@example.com" to "pw")))
        val end = PipeEnd()

        assertThat(serve(export::payload, end)).isTrue()

        assertThat(end.closed).isTrue()
        assertThat(end.error).isNull()
        val decoded = HandoffCodec.decode(end.bytes.toString(Charsets.UTF_8.name())) as HandoffCodec.Decoded.Ok
        assertThat(decoded.household).isEqualTo(household.canonical())
        assertThat(decoded.payload.device.currentProfileId).isEqualTo("zoe")
        assertThat(decoded.payload.credentials.single().email).isEqualTo("a@example.com")
    }

    @Test
    fun `an export that fails ends the pipe with an error and writes nothing`() {
        val end = PipeEnd()

        assertThat(serve({ throw IllegalStateException("database closed") }, end)).isFalse()

        assertThat(end.bytes.size()).isEqualTo(0)
        assertThat(end.closed).isFalse()
        assertThat(end.error).isNotNull()
    }

    @Test
    fun `a write cut halfway ends the pipe with an error, never a normal close`() {
        val end = PipeEnd()
        val cut = object : OutputStream() {
            override fun write(b: Int) = throw IOException("reader gone")
            override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("reader gone")
        }

        assertThat(serve({ HandoffPayload(sync = SyncCodec.encode(household)) }, end, cut)).isFalse()

        assertThat(end.closed).isFalse()
        assertThat(end.error).isNotNull()
    }

    @Test
    fun `the new package not signed with the release key is refused`() {
        callAs(10_201, HandoffPackages.NEW)
        val refused = provider().apply { callerTrusted = { false } }

        assertThrows(SecurityException::class.java) { refused.openFile(uri, "r") }
        assertThat(exported).isEqualTo(0)
    }

    @Test
    fun `the reader refuses a payload over its cap`() {
        assertThat(AndroidHandoffPeer.readCapped(ByteArrayInputStream(ByteArray(100)), max = 100)).hasLength(100)
        assertThrows(IOException::class.java) { AndroidHandoffPeer.readCapped(ByteArrayInputStream(ByteArray(101)), max = 100) }
    }

    @Test
    fun `com_replaybox's manifest has the provider behind a signature permission`() {
        assumeOld()
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS)

        val handoff = info.providers!!.single { it.authority == HandoffPackages.AUTHORITY }
        assertThat(handoff.exported).isTrue()
        assertThat(handoff.readPermission).isEqualTo(HANDOFF_PERMISSION)
        assertThat(handoff.writePermission).isEqualTo(HANDOFF_PERMISSION)
        val permission = info.permissions!!.single { it.name == HANDOFF_PERMISSION }
        assertThat(permission.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE).isEqualTo(PermissionInfo.PROTECTION_SIGNATURE)
    }

    @Test
    fun `the new package's manifest asks the permission but neither defines it nor declares the provider`() {
        assumeNew()
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS)

        assertThat(info.providers.orEmpty().map { it.authority }).doesNotContain(HandoffPackages.AUTHORITY)
        assertThat(info.permissions.orEmpty().map { it.name }).doesNotContain(HANDOFF_PERMISSION)
        assertThat(info.requestedPermissions.orEmpty().toList()).contains(HANDOFF_PERMISSION)
    }

    @Test
    fun `the update FileProvider authority is the one UpdateInstaller asks for`() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS)

        assertThat(info.providers!!.map { it.authority }).contains(UpdateInstaller.authority(context))
        assertThat(UpdateInstaller.authority(context)).isEqualTo("${context.packageName}.updates")
    }

    private companion object {
        const val HANDOFF_PERMISSION = "com.replaybox.permission.HANDOFF"
    }
}
