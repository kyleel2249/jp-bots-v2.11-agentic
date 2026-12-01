package com.scalper.bot.data

import android.content.Context
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.scalper.bot.exchange.VenueCredentials

/**
 * Stores venue API secrets on-device inside EncryptedSharedPreferences (AES256-GCM,
 * keys held in the Android Keystore). Secrets never leave the device unencrypted and
 * are never written to Firestore.
 */
class SecureCredentialStore(context: Context) {

    private val prefs = run {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "scalper_secure_prefs",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun save(credentials: VenueCredentials) {
        val id = credentials.venue.id
        prefs.edit()
            .putString("$id.apiKey", credentials.apiKey)
            .putString("$id.apiSecret", credentials.apiSecret)
            .putString("$id.passphrase", credentials.passphrase)
            .putBoolean("$id.testnet", credentials.testnetOrDemo)
            .putString("$id.bridgeBaseUrl", credentials.bridgeBaseUrl)
            .putString("$id.bridgeToken", credentials.bridgeToken)
            .apply()
        Log.i(TAG, "Stored credentials for ${credentials.venue.displayName}")
    }

    fun load(venue: Venue): VenueCredentials? {
        val id = venue.id
        val key = prefs.getString("$id.apiKey", null) ?: return null
        val secret = prefs.getString("$id.apiSecret", null) ?: return null
        return VenueCredentials(
            venue = venue,
            apiKey = key,
            apiSecret = secret,
            passphrase = prefs.getString("$id.passphrase", "").orEmpty(),
            testnetOrDemo = prefs.getBoolean("$id.testnet", false),
            bridgeBaseUrl = prefs.getString("$id.bridgeBaseUrl", "").orEmpty(),
            bridgeToken = prefs.getString("$id.bridgeToken", "").orEmpty()
        )
    }

    fun clear(venue: Venue) {
        val id = venue.id
        prefs.edit()
            .remove("$id.apiKey")
            .remove("$id.apiSecret")
            .remove("$id.passphrase")
            .remove("$id.testnet")
            .remove("$id.bridgeBaseUrl")
            .remove("$id.bridgeToken")
            .apply()
    }

    fun connectedVenues(): List<Venue> = Venue.entries.filter { load(it) != null }

    companion object {
        private const val TAG = "SecureCredentialStore"
    }
}
