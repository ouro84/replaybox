package com.replaybox.core.google

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * The sign-in kept at rest. Play services keeps the grant itself: Replaybox only remembers that the
 * household signed in, with which account ([email], also used to pin the account), and whether Google
 * refused the grant since ([needsSignIn]). [toString] hides the e-mail.
 */
data class StoredGoogleSession(val email: String?, val needsSignIn: Boolean) {
    override fun toString(): String = "StoredGoogleSession(email=${if (email != null) "yes" else "no"}, needsSignIn=$needsSignIn)"
}

/** Where the Google sign-in is kept: [EncryptedGoogleTokenStore] on the device, a fake in tests. */
interface GoogleTokenStore {
    fun read(): StoredGoogleSession?

    fun save(session: StoredGoogleSession)

    fun clear()
}

/**
 * The Google sign-in at rest, encrypted with an Android Keystore-backed master key like the Provider
 * credentials ([com.replaybox.core.account.CredentialStore]), in its own file [FILE_NAME] (the e-mail
 * is personal data). The access token never lands here: it lives in memory only. Every call touches
 * the Keystore and the disk (writes `commit()`): call it off the main thread, as [GoogleAccount] does.
 */
class EncryptedGoogleTokenStore(context: Context) : GoogleTokenStore {

    private val appContext = context.applicationContext

    private val prefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun read(): StoredGoogleSession? {
        if (!prefs.getBoolean(KEY_SIGNED_IN, false)) return null
        return StoredGoogleSession(
            email = prefs.getString(KEY_EMAIL, null),
            needsSignIn = prefs.getBoolean(KEY_NEEDS_SIGN_IN, false),
        )
    }

    override fun save(session: StoredGoogleSession) {
        val editor = prefs.edit().clear()
        editor.putBoolean(KEY_SIGNED_IN, true)
        session.email?.let { editor.putString(KEY_EMAIL, it) }
        editor.putBoolean(KEY_NEEDS_SIGN_IN, session.needsSignIn)
        editor.commit()
    }

    override fun clear() {
        prefs.edit().clear().commit()
    }

    companion object {
        const val FILE_NAME = "replaybox_google_sync"
        private const val KEY_SIGNED_IN = "signed_in"
        private const val KEY_EMAIL = "email"
        private const val KEY_NEEDS_SIGN_IN = "needs_sign_in"
    }
}
