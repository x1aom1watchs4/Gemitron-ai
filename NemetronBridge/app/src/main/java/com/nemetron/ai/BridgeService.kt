package com.nemetron.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.compose.runtime.mutableStateOf
import org.json.JSONObject

class BridgeService : Service() {
    private var watch: WatchLink? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("Nemetron Bridge")
                .setContentText("Фоновая связь с часами активна")
                .setOngoing(true)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("Nemetron Bridge")
                .setContentText("Фоновая связь с часами активна")
                .setOngoing(true)
                .build()
        }
        startForeground(NOTIFICATION_ID, notification)
        val ai = AiClient(SecureStore(applicationContext))
        watch = WatchLink(applicationContext, ai) { message ->
            status.value = message
        }.also { it.connect() }
        status.value = "Фоновый мост запускается…"
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        watch?.disconnect()
        watch = null
        instance = null
        status.value = "Фоновая связь остановлена"
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "Nemetron Bridge", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    companion object {
        private const val CHANNEL = "nemetron_bridge"
        private const val NOTIFICATION_ID = 41
        @Volatile private var instance: BridgeService? = null
        val status = mutableStateOf("Не подключено")

        fun start(context: Context) {
            val intent = Intent(context, BridgeService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun ping() {
            instance?.watch?.send(JSONObject().put("t", "ping"))
                ?: run { status.value = "Сначала запустите фоновый мост" }
        }
    }
}
