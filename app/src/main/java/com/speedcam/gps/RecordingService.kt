package com.speedcam.gps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Foreground service som håller inspelning/vakt vid liv när appen läggs
 * i bakgrunden eller skärmen släcks. Själva kameran ägs fortfarande av
 * MainActivity; tjänsten står för notisen och processprioriteten.
 *
 * Begränsning: Android kan ändå stoppa kameran på vissa telefoner när
 * appen varit länge i bakgrunden, och förhandsvisning/dubbelkamera
 * kräver i praktiken förgrund. Notisbehörighet krävs inte för att
 * tjänsten ska fungera, men utan den syns notisen bara i inställningar.
 */
class RecordingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: LanguageStore.tr(this, "SpeedCam är aktiv")
        createChannel()
        val notification = buildNotification(text)
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        if (Build.VERSION.SDK_INT >= 30) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        runCatching { startForeground(NOTIFICATION_ID, notification, types) }
            .onFailure { runCatching { startForeground(NOTIFICATION_ID, notification) } }
        return START_STICKY
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        // Kanalnamn/beskrivning på valt språk (v10.38). Kanalen skapas
        // om vid varje start: Android uppdaterar då namn/beskrivning på
        // befintlig kanal, så språkbyte slår igenom även här – tidigare
        // skapades kanalen en gång på svenska och bytte aldrig språk.
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                LanguageStore.tr(this, "SpeedCam inspelning och vakt"),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = LanguageStore.tr(
                    this@RecordingService,
                    "Visas medan SpeedCam spelar in eller vaktar",
                )
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("SpeedCam GPS")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "speedcam_recording"
        private const val NOTIFICATION_ID = 1028
        private const val EXTRA_TEXT = "text"

        /** Startar/uppdaterar tjänsten. Anropas från förgrund (krav för kamera/mikrofon-typ). */
        fun start(context: Context, text: String) {
            val intent = Intent(context, RecordingService::class.java).putExtra(EXTRA_TEXT, text)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, RecordingService::class.java)) }
        }
    }
}
