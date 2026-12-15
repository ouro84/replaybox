package com.replaybox.core.google

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** How the household's Google account was signed in on this device. */
enum class GoogleSignInMethod {
    /** Box: device code typed on google.com/device, refresh token kept by Replaybox. */
    DEVICE_CODE,

    /** Phone: the system account picker; Play services keeps the grant, no refresh token here. */
    ACCOUNT_PICKER,
}

/**
 * The sign-in kept at rest. [refreshToken] is null for [GoogleSignInMethod.ACCOUNT_PICKER] and once
 * Google revoked the grant ([needsSignIn]). [toString] hides the token and the e-mail.
 */
data class StoredGoogleSession(
    val method: GoogleSignInMethod,
    val refreshToken: String?,
    val email: String?,
    val needsSignIn: Boolean,
) {
    override fun toString(): String =
        "StoredGoogleSession(method=$method, refreshToken=${if (refreshToken != null) "yes" else "no"}, needsSignIn=$needsSignIn)"
}

/** Where the Google sign-in is kept: [EncryptedGoogleTokenStore] on the device, a fake in tests. */
interface GoogleTokenStore {
    fun read(): StoredGoogleSession?

    fun save(session: StoredGoogleSession)

    fun clear()
}

/**
 * The Google sign-in at rest, encrypted with an Android Keystore-backed master key like the Provider
 * credentials ([com.replaybox.core.account.CredentialStore]), in its own file [FILE_NAME]. The access
 * token never lands here: it lives in memory only.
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
        val method = prefs.getString(KEY_METHOD, null)
            ?.let { name -> GoogleSignInMethod.values().firstOrNull { it.name == name } }
            ?: return null
        return StoredGoogleSession(
            method = method,
            refreshToken = prefs.getString(KEY_REFRESH_TOKEN, null),
            email = prefs.getString(KEY_EMAIL, null),
            needsSignIn = prefs.getBoolean(KEY_NEEDS_SIGN_IN, false),
        )
    }

    override fun save(session: StoredGoogleSession) {
        val editor = prefs.edit().clear()
        editor.putString(KEY_METHOD, session.method.name)
        session.refreshToken?.let { editor.putString(KEY_REFRESH_TOKEN, it) }
        session.email?.let { editor.putString(KEY_EMAIL, it) }
        editor.putBoolean(KEY_NEEDS_SIGN_IN, session.needsSignIn)
        editor.apply()
    }

    override fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        const val FILE_NAME = "replaybox_google_sync"
        private const val KEY_METHOD = "method"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_EMAIL = "email"
        private const val KEY_NEEDS_SIGN_IN = "needs_sign_in"
    }
}
