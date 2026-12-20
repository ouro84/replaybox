package com.replaybox.app.handoff

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import com.replaybox.app.ui.SharedPrefsQualityCapStore
import com.replaybox.core.handoff.HandoffDevice
import com.replaybox.core.handoff.HandoffDeviceStore
import com.replaybox.core.handoff.HandoffFlags
import com.replaybox.core.handoff.HandoffPackages
import com.replaybox.core.handoff.HandoffPeer
import com.replaybox.core.handoff.HandoffSigner
import com.replaybox.core.handoff.SyncReconnectStore
import com.replaybox.core.profile.SharedPrefsProfileSelection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * `x-auth-device-id` of the M6+ chain: a random UUID made once per install, in plain prefs (an
 * install identifier, not a secret). The handoff carries it so M6+ keeps seeing the same device.
 */
class M6DeviceIdStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    fun read(): String? = prefs.getString(KEY_DEVICE_ID, null)

    @Synchronized
    fun getOrCreate(newId: () -> String): String {
        read()?.let { return it }
        val id = newId()
        prefs.edit().putString(KEY_DEVICE_ID, id).apply()
        return id
    }

    /** On disk when it returns; false when the write failed. */
    fun restore(id: String): Boolean = prefs.edit().putString(KEY_DEVICE_ID, id).commit()

    private companion object {
        const val PREFS_FILE = "replaybox_m6_device"
        const val KEY_DEVICE_ID = "device_id"
    }
}

/**
 * [HandoffDevice] in the app's SharedPreferences: `profiles` (current), `playback` (max_height),
 * `replaybox_m6_device` ([m6Device], the app's one instance). [restore] commits each value: they
 * are on disk before the import writes its done flag.
 */
class SharedPrefsHandoffDeviceStore(context: Context, private val m6Device: M6DeviceIdStore) : HandoffDeviceStore {
    private val selection = SharedPrefsProfileSelection(context)
    private val quality = SharedPrefsQualityCapStore(context)

    override fun read(): HandoffDevice = HandoffDevice(selection.currentId(), quality.load(), m6Device.read())

    override fun restore(device: HandoffDevice) {
        device.currentProfileId?.let { check(selection.selectNow(it)) { "current Profile not written" } }
        device.maxHeight?.let { check(quality.saveNow(it)) { "quality cap not written" } }
        device.m6DeviceId?.let { check(m6Device.restore(it)) { "M6+ device id not written" } }
    }
}

/**
 * The import's marks and the « Reconnecte la Synchro » one, in their own plain prefs file
 * (`replaybox_handoff`): dates and booleans, nothing sensitive.
 */
class SharedPrefsHandoffFlags(context: Context) : HandoffFlags, SyncReconnectStore {
    private val prefs = context.getSharedPreferences("replaybox_handoff", Context.MODE_PRIVATE)

    override fun importedAt(): Long? = prefs.getLong(KEY_IMPORTED_AT, 0L).takeIf { it > 0 }

    override fun started(): Boolean = prefs.getBoolean(KEY_STARTED, false)

    override fun pending(): Boolean = prefs.getBoolean(KEY_PENDING, false)

    // commit(): the marks must be on disk before the writes they guard.
    override fun markStarted() {
        check(prefs.edit().putBoolean(KEY_STARTED, true).commit()) { "started mark not written" }
    }

    override fun markPending() {
        check(prefs.edit().putBoolean(KEY_PENDING, true).commit()) { "pending mark not written" }
    }

    override fun markImported(at: Long) {
        check(prefs.edit().putLong(KEY_IMPORTED_AT, at).commit()) { "done flag not written" }
    }

    // The « Reconnecte la Synchro » marks: apply(), the prefs read them back from memory at once;
    // a write lost to a crash costs at most one more showing of the notice.
    override fun syncReconnected(): Boolean = prefs.getBoolean(KEY_SYNC_RECONNECTED, false)

    override fun markSyncReconnected() {
        prefs.edit().putBoolean(KEY_SYNC_RECONNECTED, true).apply()
    }

    override fun oldOutdatedSeen(): Boolean = prefs.getBoolean(KEY_OLD_OUTDATED_SEEN, false)

    override fun markOldOutdatedSeen() {
        prefs.edit().putBoolean(KEY_OLD_OUTDATED_SEEN, true).apply()
    }

    override fun reconnectFirstShownAt(): Long? = prefs.getLong(KEY_RECONNECT_FIRST_SHOWN_AT, 0L).takeIf { it > 0 }

    override fun reconnectShownCount(): Int = prefs.getInt(KEY_RECONNECT_SHOWN_COUNT, 0)

    override fun markReconnectShown(at: Long) {
        prefs.edit()
            .putLong(KEY_RECONNECT_FIRST_SHOWN_AT, reconnectFirstShownAt() ?: at)
            .putInt(KEY_RECONNECT_SHOWN_COUNT, reconnectShownCount() + 1)
            .apply()
    }

    override fun restampReconnectFirstShown(at: Long) {
        prefs.edit().putLong(KEY_RECONNECT_FIRST_SHOWN_AT, at).apply()
    }

    private companion object {
        const val KEY_STARTED = "started"
        const val KEY_PENDING = "pending"
        const val KEY_IMPORTED_AT = "imported_at"
        const val KEY_SYNC_RECONNECTED = "sync_reconnected"
        const val KEY_OLD_OUTDATED_SEEN = "old_outdated_seen"
        const val KEY_RECONNECT_FIRST_SHOWN_AT = "sync_reconnect_first_shown_at"
        const val KEY_RECONNECT_SHOWN_COUNT = "sync_reconnect_shown_count"
    }
}

/** com.replaybox through the PackageManager and its [HandoffProvider]. */
class AndroidHandoffPeer(private val context: Context) : HandoffPeer {

    override fun installed(): Boolean = try {
        context.packageManager.getPackageInfo(HandoffPackages.OLD, 0)
        true
    } catch (error: PackageManager.NameNotFoundException) {
        false
    }

    override fun sameSigner(): Boolean = signedLikeReplaybox(context, HandoffPackages.OLD)

    override fun providerPackage(): String? =
        context.packageManager.resolveContentProvider(HandoffPackages.AUTHORITY, 0)?.packageName

    override suspend fun read(): String = withContext(Dispatchers.IO) {
        val pfd = context.contentResolver.openFileDescriptor(PAYLOAD_URI, "r") ?: throw IOException("no payload")
        // The payload stays in memory: never copied to a file, its bytes zeroed once decoded to text.
        val bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            readCapped(input).also { pfd.checkError() }
        }
        try {
            String(bytes, Charsets.UTF_8)
        } finally {
            bytes.fill(0)
        }
    }

    companion object {
        val PAYLOAD_URI: Uri = Uri.parse("content://${HandoffPackages.AUTHORITY}/${HandoffPackages.PATH}")

        /** Far above a household's payload (hundreds of kB at most): a bigger one is refused, not read. */
        const val MAX_BYTES = 16 * 1024 * 1024

        /** Reads at most [max] bytes; every intermediate buffer is zeroed, the caller zeroes the result. */
        fun readCapped(input: InputStream, max: Int = MAX_BYTES): ByteArray {
            val out = WipingBuffer()
            val buffer = ByteArray(64 * 1024)
            try {
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (out.size() + read > max) throw IOException("payload over $max bytes")
                    out.write(buffer, 0, read)
                }
                return out.toByteArray()
            } finally {
                buffer.fill(0)
                out.wipe()
            }
        }

        /**
         * Whether [packageName] is signed like this app with the release key ([HandoffSigner]):
         * from API 28 the release certificate itself, before it matching signatures.
         */
        fun signedLikeReplaybox(context: Context, packageName: String): Boolean {
            val packages = context.packageManager
            return HandoffSigner.trusted(
                sdkInt = Build.VERSION.SDK_INT,
                hasReleaseCert = {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        packages.hasSigningCertificate(packageName, HandoffSigner.releaseCertDigest(), PackageManager.CERT_INPUT_SHA256)
                },
                signaturesMatch = { packages.checkSignatures(packageName, context.packageName) == PackageManager.SIGNATURE_MATCH },
            )
        }
    }

    /** A byte buffer that can zero its backing array (the smaller ones it outgrew are left to the GC). */
    private class WipingBuffer : ByteArrayOutputStream() {
        fun wipe() = buf.fill(0)
    }
}
