package com.nemetron.ai

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.content.pm.ServiceInfo
import androidx.compose.runtime.mutableStateOf

class BridgeService : Service() {
    private var watch: WatchLink? = null
    private val handler = Handler(Looper.getMainLooper())
    private var stopping = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
        try {
            val notification = notification()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: SecurityException) {
            stopping = true
            status.value = "Разрешите доступ к ближайшим устройствам и запустите Bridge заново"
            stopSelf()
            return
        }
        active.value = true
        status.value = "Фоновый мост запускается…"
        val ai = AiClient(SecureStore(applicationContext))
        watch = WatchLink(applicationContext, ai) { message ->
            handler.post { if (!stopping) status.value = message }
        }.also { it.connect() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || stopping) {
            stopping = true
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopping = true
        watch?.disconnect()
        watch = null
        handler.removeCallbacksAndMessages(null)
        instance = null
        active.value = false
        if (status.value != "Разрешите доступ к ближайшим устройствам и запустите Bridge заново") {
            status.value = "Фоновая связь остановлена"
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2, Intent(this, BridgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Nemetron Bridge")
            .setContentText("Связь с часами в фоне • экран можно выключить")
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Остановить", stop).build())
            .build()
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Nemetron Bridge", NotificationManager.IMPORTANCE_LOW))
    }

    companion object {
        private const val CHANNEL = "nemetron_bridge"
        private const val NOTIFICATION_ID = 41
        private const val ACTION_STOP = "com.nemetron.ai.STOP_BRIDGE"
        @Volatile private var instance: BridgeService? = null
        val status = mutableStateOf("Не подключено")
        val active = mutableStateOf(false)

        fun start(context: Context) {
            context.startForegroundService(Intent(context, BridgeService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BridgeService::class.java))
        }

        fun ping() {
            instance?.watch?.ping()
                ?: run { status.value = "Сначала запустите фоновый мост" }
        }
    }
}
