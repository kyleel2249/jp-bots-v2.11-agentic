package com.scalper.bot

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.PersistentCacheSettings
import com.scalper.bot.data.FirestoreRepository
import com.scalper.bot.data.SecureCredentialStore

/**
 * Application entry point.
 *
 * FirebaseAutoInit already runs from the provider declared in the merged manifest
 * once google-services.json is present. This class makes initialisation explicit so
 * Firestore offline persistence is configured before any repository is touched.
 */
class ScalperApplication : Application() {

    lateinit var repository: FirestoreRepository
        private set

    lateinit var credentials: SecureCredentialStore
        private set

    override fun onCreate() {
        super.onCreate()

        if (FirebaseApp.getApps(this).isEmpty()) {
            FirebaseApp.initializeApp(this)
        }

        val firestore = FirebaseFirestore.getInstance()
        // PersistentCacheSettings enables offline durability and is the supported
        // replacement for the deprecated setPersistenceEnabled / setCacheSettings pair.
        firestore.firestoreSettings = FirebaseFirestoreSettings.Builder()
            .setLocalCacheSettings(
                PersistentCacheSettings.newBuilder()
                    .setSizeBytes(50L * 1024 * 1024)
                    .build()
            )
            .build()

        repository = FirestoreRepository(firestore)
        credentials = SecureCredentialStore(this)

        createAlertChannel()
    }

    private fun createAlertChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.channel_alerts_name),
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = getString(R.string.channel_alerts_desc)
                    }
                )
            }
        }
    }

    companion object {
        const val CHANNEL_ID = "trading_alerts"
    }
}
