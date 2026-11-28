package com.cleantv.mobile.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import com.cleantv.mobile.MainActivity
import com.cleantv.mobile.relay.HlsRelayServer
import com.cleantv.mobile.relay.StreamSource

class CastRelayService : Service() {
    companion object {
        const val CHANNEL_ID = "cleantv_cast_channel"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.cleantv.mobile.ACTION_STOP"
        const val EXTRA_URL = "extra_url"
        const val EXTRA_AUDIO_URL = "extra_audio_url"
        const val EXTRA_REFERER = "extra_referer"
        const val EXTRA_UA = "extra_ua"
        const val EXTRA_COOKIE = "extra_cookie"
        const val EXTRA_TITLE = "extra_title"
        const val RELAY_PORT = 8088
    }

    inner class LocalBinder : Binder() {
        fun getService(): CastRelayService = this@CastRelayService
    }

    private val binder = LocalBinder()
    private lateinit var relayServer: HlsRelayServer

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        relayServer = HlsRelayServer(this, RELAY_PORT)
        relayServer.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            relayServer.currentSource = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val url = intent?.getStringExtra(EXTRA_URL)
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "CleanTV"
        if (!url.isNullOrBlank()) {
            relayServer.currentSource = StreamSource(
                url = url,
                audioUrl = intent.getStringExtra(EXTRA_AUDIO_URL).orEmpty(),
                referer = intent.getStringExtra(EXTRA_REFERER).orEmpty(),
                userAgent = intent.getStringExtra(EXTRA_UA).orEmpty(),
                cookie = intent.getStringExtra(EXTRA_COOKIE).orEmpty(),
            )
            startForeground(NOTIF_ID, buildNotification("Đang phát: $title"))
        } else {
            startForeground(NOTIF_ID, buildNotification("CleanTV đang giữ kết nối phát lên TV"))
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        relayServer.stop()
        super.onDestroy()
    }

    fun updateSource(source: StreamSource, title: String) {
        relayServer.currentSource = source
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification("Đang phát: $title"))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "CleanTV Cast",
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, CastRelayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("CleanTV Mobile")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "Dừng", stopIntent).build())
            .setOngoing(true)
            .build()
    }
}
