package com.scalper.bot.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.scalper.bot.MainActivity
import com.scalper.bot.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the autonomous scalper alive while the app is
 * backgrounded. Android requires a visible notification for this, hence the
 * `dataSync` foreground service type declared in the manifest.
 */
class MarketDataService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tickJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Standby", "Capital protection active"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pair = intent?.getStringExtra(EXTRA_PAIR) ?: "SOPHUSDT"
        val bot = intent?.getStringExtra(EXTRA_BOT) ?: "CIPHER"
        updateNotification("$bot scanning $pair", "Capital protection active")

        tickJob?.cancel()
        tickJob = scope.launch {
            while (isActive) {
                // The real exchange loop is driven by TradeScreen's LaunchedEffect while the
                // activity is alive; this keeps the process and notification warm in background.
                delay(15_000L)
            }
        }
        return START_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.channel_alerts_name),
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = getString(R.string.channel_alerts_desc)
                    }
                )
            }
        }
    }

    private fun buildNotification(title: String, body: String): Notification {
        val openApp = android.app.PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setOngoing(true)
            .setContentIntent(openApp)
            .build()
    }

    private fun updateNotification(title: String, body: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(title, body))
    }

    override fun onDestroy() {
        tickJob?.cancel()
        scope.launch { }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "trading_alerts"
        private const val NOTIFICATION_ID = 4201
        const val EXTRA_PAIR = "extra_pair"
        const val EXTRA_BOT = "extra_bot"

        fun start(context: Context, pair: String, bot: String) {
            val intent = Intent(context, MarketDataService::class.java).apply {
                putExtra(EXTRA_PAIR, pair)
                putExtra(EXTRA_BOT, bot)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
