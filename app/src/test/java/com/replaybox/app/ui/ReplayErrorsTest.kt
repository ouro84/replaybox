package com.replaybox.app.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.robolectric.RobolectricTestRunner
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.model.LiveChannelId
import com.replaybox.provider.arte.ArteHttpException
import com.replaybox.provider.rmc.RmcHttpException
import com.replaybox.provider.tf1.StreamResolutionException
import com.replaybox.provider.tf1.Tf1Parsers
import com.replaybox.provider.tv5monde.Tv5HttpException
import com.replaybox.provider.tv5monde.Tv5UnreadableException
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/** What the player says of an Épisode without a Flux. */
@RunWith(RobolectricTestRunner::class)
class ReplayErrorsTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun text(error: Exception, id: String = "rmc:80049") = ReplayErrors.text(context, id, error)

    @Test
    fun `an Episode the account does not open is no Chaine`() {
        val error = AccountException(AccountFailure.NOT_ALLOWED, "RMC+ gives no Flux for 80049")

        assertThat(text(error)).isEqualTo("Cet Épisode est indisponible avec ce compte, ou n'est plus en ligne.")
        assertThat(LiveErrors.text(context, LiveChannelId("rmc-story"), error) { true })
            .isEqualTo("Cette Chaîne reste indisponible avec ce compte (droits RMC+ ou zone).")
    }

    @Test
    fun `the other account steps name the broadcaster`() {
        assertThat(text(AccountException(AccountFailure.NOT_SIGNED_IN, "none"))).contains("RMC+")
        assertThat(text(AccountException(AccountFailure.NOT_SIGNED_IN, "none"), "m6:m6replay:clip_1")).contains("M6+")
    }

    @Test
    fun `an HTTP code is not shown, and a refusal is not asked again`() {
        assertThat(text(RmcHttpException(503, "HTTP 503 for /composant/contenu/80049"))).isEmpty()
        assertThat(text(ArteHttpException(503), "arte:1")).isEmpty()
        assertThat(text(IOException("Connexion à RMC+ impossible."))).isEqualTo("Connexion à RMC+ impossible.")
        assertThat(listOf(RmcHttpException(429, ""), RmcHttpException(503, ""), ArteHttpException(429), ArteHttpException(503), IOException()).map(ReplayErrors::isRefusal))
            .containsExactly(true, false, true, false, false).inOrder()
    }

    @Test
    fun `TV5MONDE+ refuses as the others do, and says a sentence or nothing`() {
        for (code in listOf(401, 403, 429)) assertThat(ReplayErrors.isRefusal(Tv5HttpException(code))).isTrue()
        for (error in listOf(Tv5HttpException(503), IOException("timeout"))) assertThat(ReplayErrors.isRefusal(error)).isFalse()
        assertThat(text(Tv5HttpException(403, "NOT_ENTITLED"), "tv5:1_7")).isEmpty()
        assertThat(text(Tv5UnreadableException(), "tv5:1_7")).isEqualTo("Réponse illisible de TV5MONDE+.")
    }

    @Test
    fun `an Episode TF1 blocks in this region is not asked again, and keeps its sentence`() {
        fun failure(code: String, geo: Boolean) =
            StreamResolutionException(Tf1Parsers.Delivery.Failure(403, code, "Contenu bloqué", geoBlocked = geo, accountOrDrm = !geo))

        assertThat(ReplayErrors.isRefusal(failure("GEOBLOCKED", geo = true))).isTrue()
        assertThat(text(failure("GEOBLOCKED", geo = true), "hpi:1")).isEqualTo("Contenu bloqué")
        assertThat(ReplayErrors.isRefusal(failure("PERMISSION_DENIED", geo = false))).isFalse()
    }
}
