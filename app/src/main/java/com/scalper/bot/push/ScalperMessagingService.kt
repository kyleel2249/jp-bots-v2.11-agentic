package com.scalper.bot.push

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Receives push alerts dispatched by the Firebase Cloud Function
 * (`notifyTradeEvent` in /firebase/functions) when a position opens, hits TP/SL,
 * or a risk guard trips.
 */
class ScalperMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.i(TAG, "FCM token refreshed")
        // The token is persisted server-side by the Cloud Function on registration;
        // the client only needs to keep FirebaseAuth signed in for routing.
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val data = message.data
        Log.i(TAG, "Push event=${data["event"]} symbol=${data["symbol"]}")
    }

    companion object {
        private const val TAG = "ScalperMessaging"
    }
}
