package com.replaybox.app.ui

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.robolectric.RobolectricTestRunner
import com.google.common.truth.Truth.assertThat
import com.replaybox.R
import com.replaybox.app.ReplayboxApplication
import com.replaybox.app.download.MediaDownloadQueue
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.data.CatalogStore
import com.replaybox.core.data.FakeCatalogDao
import com.replaybox.core.download.DownloadRecord
import com.replaybox.core.model.EpisodeId
import com.replaybox.core.model.ProgressContext
import com.replaybox.core.model.ShowId
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File

/**
 * The real [Providers] of a device without a readable account: there is no Keystore here. The app is
 * attached, not created, so nothing of its start runs.
 */
@RunWith(RobolectricTestRunner::class)
class ProvidersTest {

    @Before
    fun attach() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ReflectionHelpers.callInstanceMethod<Any?>(
            Application::class.java, ReplayboxApplication(), "attach", ClassParameter.from(Context::class.java, context),
        )
    }

    @Test
    fun `what needs an account is not listed without one`() {
        val listed = Providers.all.map { it.channel.id }

        assertThat(listed).containsAtLeast("tf1", "france-2", "arte", "tv5mondeplus")
        assertThat(listed).containsNoneOf("rmcplus", "m6", "w9")
    }

    @Test
    fun `Home hides what waits for an account, but not a download`() = runBlocking<Unit> {
        val catalog = CatalogStore(FakeCatalogDao()) { 1_000L }
        for (id in listOf("one", "two")) {
            catalog.saveProgress(EpisodeId("m6:m6replay:$id"), 600, 3600, ProgressContext(ShowId("m6:$id"), id, id, null))
        }
        suspend fun shown() = homeTop(catalog, Providers.all.map { it.channel.id }).upNext.map { it.episodeId.value }
        assertThat(shown()).isEmpty()

        val store = ReplayboxApplication.downloadStore
        val folder = File(ApplicationProvider.getApplicationContext<Context>().filesDir, MediaDownloadQueue.FOLDER)
        store.put(DownloadRecord("m6:m6replay:one", "m6:one", "one", "one", owners = listOf("foyer"), addedAt = 1, completedAt = 1))
        try {
            // No folder, as on the box: the downloads are not even read.
            assertThat(shown()).isEmpty()
            folder.mkdirs()
            assertThat(shown()).containsExactly("m6:m6replay:one")
        } finally {
            store.remove("m6:m6replay:one")
            folder.deleteRecursively()
        }
    }

    @Test
    fun `no account sentence names the box, the phone says them too`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (text in listOf(R.string.login_hint, R.string.account_error_network, R.string.account_error_not_signed_in)) {
            assertThat(context.getString(text, "M6+")).doesNotContain("boîtier")
        }
    }

    @Test
    fun `a missing account is said without naming the box, the phone says it too`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val error = AccountException(AccountFailure.NOT_SIGNED_IN, "M6+ account not signed in")

        assertThat(ReplayErrors.text(context, "m6:m6replay:clip", error)).isEqualTo("Aucun compte M6+ enregistré sur cet appareil.")
    }
}
