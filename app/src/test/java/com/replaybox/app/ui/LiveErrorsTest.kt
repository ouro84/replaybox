package com.replaybox.app.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.replaybox.core.account.AccountException
import com.replaybox.core.account.AccountFailure
import com.replaybox.core.model.LiveChannelId
import com.replaybox.provider.api.ContentUnavailableException
import com.replaybox.provider.tf1.StreamResolutionException
import com.replaybox.provider.tf1.Tf1Parsers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** « Flux indisponible » in Direct names the right account, and what to do about it. */
@RunWith(RobolectricTestRunner::class)
class LiveErrorsTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun text(channel: String, cause: Exception?, signedIn: Boolean = true) =
        LiveErrors.text(context, LiveChannelId(channel), cause) { signedIn }

    private fun account(failure: AccountFailure, code: String? = null) = AccountException(failure, "English, for logs", code)

    private fun refused(errorCode: String) =
        StreamResolutionException(Tf1Parsers.Delivery.Failure(403, errorCode, "desc", errorCode == "GEOBLOCKED", errorCode != "GEOBLOCKED"))

    @Test
    fun `an account failure names its broadcaster`() {
        assertThat(text("tmc", account(AccountFailure.INVALID_CREDENTIALS)))
            .isEqualTo("TF1+ n'accepte plus l'e-mail ou le mot de passe enregistré. Ouvre « Paramètres » puis « TF1+ » pour te reconnecter.")
        assertThat(text("6ter", account(AccountFailure.NOT_SIGNED_IN)))
            .isEqualTo("M6+ exige un compte connecté pour cette Chaîne. Ouvre « Paramètres » puis « M6+ » pour te connecter.")
        assertThat(text("w9", account(AccountFailure.REJECTED, "498"))).isEqualTo("M6+ a refusé la connexion (code 498).")
        assertThat(text("tf1", account(AccountFailure.NOT_ALLOWED)))
            .isEqualTo("Cette Chaîne reste indisponible avec ce compte (droits TF1+ ou zone).")
        assertThat(text("m6", account(AccountFailure.ACCOUNT_LOCKED))).startsWith("Compte M6+ bloqué un moment")
        assertThat(text("m6", account(AccountFailure.SERVICE))).startsWith("M6+ ne répond pas comme prévu")
        assertThat(text("rmc-story", account(AccountFailure.NOT_SIGNED_IN))).startsWith("RMC+ exige un compte connecté pour cette Chaîne.")
        assertThat(text("rmc-life", account(AccountFailure.REJECTED, "CSRF_ORIGIN_REJECTED")))
            .isEqualTo("RMC+ a refusé la connexion (code CSRF_ORIGIN_REJECTED).")
    }

    @Test
    fun `a refused Flux depends on the zone and on the account`() {
        assertThat(text("tf1", refused("GEOBLOCKED"))).isEqualTo("Ce contenu est bloqué dans ta zone.")
        assertThat(text("lci", refused("PERMISSION_DENIED"), signedIn = false)).startsWith("TF1+ exige un compte connecté")
        assertThat(text("lci", refused("PERMISSION_DENIED"))).startsWith("Cette Chaîne reste indisponible avec ce compte")
    }

    @Test
    fun `a Chaine that France TV does not broadcast here says so`() {
        assertThat(text("la1ere-guadeloupe", ContentUnavailableException(ContentUnavailableException.Reason.GEOBLOCKED)))
            .isEqualTo("Ce contenu est bloqué dans ta zone.")
    }

    @Test
    fun `other failures say nothing of an account`() {
        assertThat(text("france-2", IOException("HTTP 503"))).isEqualTo("Cette Chaîne ne répond pas pour l'instant.")
        assertThat(text("m6", null)).isEqualTo("La lecture s'est interrompue.")
        // France TV has no account to blame.
        for (channel in listOf("france-2", "arte", "bfm-tv")) {
            assertThat(text(channel, refused("PERMISSION_DENIED"), signedIn = false)).isEqualTo("Cette Chaîne ne répond pas pour l'instant.")
        }
    }
}
