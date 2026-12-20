package com.replaybox.app.update

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpdateInstallerTest {

    @Suppress("DEPRECATION")
    @Test
    fun `the old-app chip's installer answers with a result and may read the apk`() {
        val uri = Uri.parse("content://io.github.ouro84.replaybox.updates/updates/old/replaybox-1.1.1.apk")
        val intent = UpdateInstaller.returningIntent(uri)
        assertThat(intent.action).isEqualTo(Intent.ACTION_INSTALL_PACKAGE)
        assertThat(intent.data).isEqualTo(uri)
        assertThat(intent.type).isEqualTo("application/vnd.android.package-archive")
        assertThat(intent.getBooleanExtra(Intent.EXTRA_RETURN_RESULT, false)).isTrue()
        assertThat(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        // Started for a result from MainActivity: never a new task.
        assertThat(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK).isEqualTo(0)
    }
}
