package com.replaybox.core.account

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Opens an encrypted prefs file with the app's Keystore master key. Every encrypted file keeps
 * its Tink keysets in one shared prefs file: two first opens at once (the local handoff writing
 * the accounts while a screen reads one) could each create a keyset and the last write would
 * win, leaving values encrypted with a lost key. One process-wide lock makes the opens one at a time.
 */
object EncryptedPrefs {
    fun open(context: Context, fileName: String): SharedPreferences = synchronized(this) {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            fileName,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }
}
