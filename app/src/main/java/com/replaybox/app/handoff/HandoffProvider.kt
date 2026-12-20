package com.replaybox.app.handoff

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import com.replaybox.app.ReplayboxApplication
import com.replaybox.core.handoff.HandoffAccess
import com.replaybox.core.handoff.HandoffCodec
import com.replaybox.core.handoff.HandoffExport
import com.replaybox.core.handoff.HandoffPackages
import com.replaybox.core.handoff.HandoffSigner
import kotlinx.coroutines.runBlocking
import com.replaybox.core.handoff.HandoffPayload
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.concurrent.thread

/**
 * Export side of the local handoff (SPEC « Transfert local »), in com.replaybox only (manifest
 * overlay `src/handoffExport`). The manifest asks the signature permission `HANDOFF`; on top of it
 * every read checks that this app is com.replaybox and that the caller is exactly the new package,
 * signed with the release key ([com.replaybox.core.handoff.HandoffSigner]: the permission alone
 * also lets an APK signed with the kit's older debug key in, from API 28). The payload goes
 * through a reliable pipe written by a thread: never a file, never a log.
 */
class HandoffProvider : ContentProvider() {

    /** This app's package; the context's by default, set in tests so they run in either build. */
    internal var selfPackage: () -> String = { context!!.packageName }

    /** The exporter; the app's own by default, a fake in tests. */
    internal var exporter: () -> HandoffExport = { ReplayboxApplication.handoffExport() }

    /** Whether the calling uid is signed with the release key; the PackageManager's answer by default, a fake in tests. */
    internal var callerTrusted: (callingUid: Int) -> Boolean = { uid ->
        val packages = context!!.packageManager
        HandoffSigner.trusted(
            sdkInt = Build.VERSION.SDK_INT,
            hasReleaseCert = {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    packages.hasSigningCertificate(uid, HandoffSigner.releaseCertDigest(), PackageManager.CERT_INPUT_SHA256)
            },
            signaturesMatch = { packages.checkSignatures(Process.myUid(), uid) == PackageManager.SIGNATURE_MATCH },
        )
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = context ?: throw FileNotFoundException("not attached")
        val callingUid = Binder.getCallingUid()
        val packages = context.packageManager
        val allowed = HandoffAccess.allowed(
            selfPackage = selfPackage(),
            callerPackages = packages.getPackagesForUid(callingUid),
            sameSigner = { callerTrusted(callingUid) },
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
            val served = serve(
                payload = export::payload,
                out = FileOutputStream(write.fileDescriptor),
                close = write::close,
                closeWithError = { runCatching { write.closeWithError(it) } },
                log = { Log.i(TAG, it) },
            )
            if (served) Log.i(TAG, "served")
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

    internal companion object {
        private const val TAG = "Handoff"

        /**
         * Writes the encoded payload to [out], then [close]: the reader sees a normal end only after
         * the whole payload. Any failure, building or writing, ends with [closeWithError] instead,
         * so the reader's `checkError()` throws: never a short payload taken as the whole one.
         * The bytes are zeroed once written. [log] gets the class of a failure only.
         */
        fun serve(
            payload: suspend () -> HandoffPayload,
            out: OutputStream,
            close: () -> Unit,
            closeWithError: (String) -> Unit,
            log: (String) -> Unit,
        ): Boolean {
            val bytes = try {
                HandoffCodec.encode(runBlocking { payload() }).toByteArray(Charsets.UTF_8)
            } catch (error: Exception) {
                // The class only: a message could quote a value.
                log("export failed: ${error.javaClass.simpleName}")
                closeWithError("export failed")
                return false
            }
            return try {
                out.write(bytes)
                out.flush()
                close()
                true
            } catch (error: Exception) {
                log("export failed: ${error.javaClass.simpleName}")
                closeWithError("export failed")
                false
            } finally {
                bytes.fill(0)
            }
        }
    }
}
