package com.replaybox.app.handoff

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import com.replaybox.app.ReplayboxApplication
import com.replaybox.core.handoff.HandoffAccess
import com.replaybox.core.handoff.HandoffCodec
import com.replaybox.core.handoff.HandoffExport
import com.replaybox.core.handoff.HandoffPackages
import kotlinx.coroutines.runBlocking
import java.io.FileNotFoundException
import kotlin.concurrent.thread

/**
 * Export side of the local handoff (SPEC « Transfert local »), in com.replaybox only (manifest
 * overlay `src/handoffExport`). The manifest asks the signature permission `HANDOFF`; on top of it
 * every read checks that this app is com.replaybox and that the caller is exactly the new package,
 * signed by the same certificate. The payload goes through a reliable pipe written by a thread:
 * never a file, never a log.
 */
class HandoffProvider : ContentProvider() {

    /** The exporter; the app's own by default, a fake in tests. */
    internal var exporter: () -> HandoffExport = { ReplayboxApplication.handoffExport() }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = context ?: throw FileNotFoundException("not attached")
        val callingUid = Binder.getCallingUid()
        val packages = context.packageManager
        val allowed = HandoffAccess.allowed(
            selfPackage = context.packageName,
            callerPackages = packages.getPackagesForUid(callingUid),
            sameSigner = packages.checkSignatures(Process.myUid(), callingUid) == PackageManager.SIGNATURE_MATCH,
        )
        if (!allowed) {
            Log.w(TAG, "refused uid $callingUid")
            throw SecurityException("handoff refused")
        }
        if (mode != "r") throw SecurityException("read only")
        if (uri.pathSegments != listOf(HandoffPackages.PATH)) throw FileNotFoundException("unknown path")
        val export = exporter()
        val (read, write) = ParcelFileDescriptor.createReliablePipe()
        thread(name = "handoff-export") {
            try {
                val bytes = HandoffCodec.encode(runBlocking { export.payload() }).toByteArray(Charsets.UTF_8)
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(bytes) }
                Log.i(TAG, "served")
            } catch (error: Exception) {
                // The class only: a message could quote a value.
                Log.w(TAG, "export failed: ${error.javaClass.simpleName}")
                runCatching { write.closeWithError("export failed") }
            }
        }
        return read
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? =
        throw UnsupportedOperationException("no query")

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("read only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = throw UnsupportedOperationException("read only")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int =
        throw UnsupportedOperationException("read only")

    private companion object {
        const val TAG = "Handoff"
    }
}
