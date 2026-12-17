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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/**
 * Foreground service som äger kamerans livscykel (v10.43, enligt
 * v10.30-planen). CameraX binder mot [cameraLifecycleOwner] i stället
 * för aktivitetens livscykel, så inspelningen inte dör när skärmen
 * släcks eller appen läggs i bakgrunden – tjänsten håller processen
 * vid liv med notisen och kamera/mikrofon/plats-typerna.
 *
 * Ärlig gräns: om Android ändå dödar processen (tvångsstopp, extrem
 * batterioptimering) dör inspelningen. Dubbelkamera i bakgrunden är
 * osäkrast på vissa telefoner. Båda avgörs av telefontest
 * (2-minuterstestet med släckt skärm), inte av enhetstester.
 */
class RecordingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        markServiceAlive(true)
    }

    override fun onDestroy() {
        markServiceAlive(false)
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SAVE -> {
                // SPARA från notisen: samma väg som SPARA-knappen.
                saveHandler?.invoke()
                return START_STICKY
            }
            ACTION_STOP -> {
                stopHandler?.invoke()
                return START_STICKY
            }
        }
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: LanguageStore.tr(this, "SpeedCam är aktiv")
        createChannel()
        val notification = buildNotification(text)
        // Bara typer vars behörighet faktiskt beviljats (v10.49):
        // nekad mikrofon/plats/kamera gjorde att startForeground
        // aldrig lyckades och tjänsten kraschade efter ~5 s.
        var types = 0
        fun granted(perm: String) =
            androidx.core.content.ContextCompat.checkSelfPermission(this, perm) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted(android.Manifest.permission.ACCESS_FINE_LOCATION) ||
            granted(android.Manifest.permission.ACCESS_COARSE_LOCATION)) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 30) {
            if (granted(android.Manifest.permission.CAMERA)) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            if (granted(android.Manifest.permission.RECORD_AUDIO)) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
        }
        if (types != 0) {
            runCatching { startForeground(NOTIFICATION_ID, notification, types) }
                .onFailure { runCatching { startForeground(NOTIFICATION_ID, notification) } }
        } else {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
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
        fun actionIntent(action: String, requestCode: Int): PendingIntent =
            PendingIntent.getService(
                this,
                requestCode,
                Intent(this, RecordingService::class.java).setAction(action),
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
            // SPARA/STOPPA direkt från notisen (v10.43) så inspelning
            // kan låsas/stoppas med släckt skärm utan att öppna appen.
            .addAction(0, LanguageStore.tr(this, "💾 SPARA"), actionIntent(ACTION_SAVE, 1))
            .addAction(0, LanguageStore.tr(this, "STOPPA"), actionIntent(ACTION_STOP, 2))
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "speedcam_recording"
        private const val NOTIFICATION_ID = 1028
        private const val EXTRA_TEXT = "text"
        const val ACTION_SAVE = "com.speedcamgps.app.action.SAVE"
        const val ACTION_STOP = "com.speedcamgps.app.action.STOP"

        /**
         * Livscykelägare för CameraX (v10.43). STARTED så länge
         * processen lever; kameran binds mot den här i stället för
         * aktiviteten, så aktivitetens onStop/onDestroy (släckt
         * skärm, annan app i förgrund) inte river inspelningen.
         * Foreground service håller processen vid liv under
         * inspelning/vakt. Registret sätts aldrig till DESTROYED
         * medan processen lever – ombindning sker via unbindAll.
         */
        val cameraLifecycleOwner: LifecycleOwner = object : LifecycleOwner {
            override val lifecycle: Lifecycle get() = cameraRegistry
        }

        private val cameraRegistry: LifecycleRegistry =
            LifecycleRegistry(cameraLifecycleOwner).apply {
                currentState = Lifecycle.State.STARTED
            }

        /** Sant medan tjänsten faktiskt kör (för status/diagnostik). */
        @Volatile
        var serviceAlive: Boolean = false
            private set

        private fun markServiceAlive(alive: Boolean) {
            serviceAlive = alive
            if (alive && cameraRegistry.currentState < Lifecycle.State.STARTED) {
                cameraRegistry.currentState = Lifecycle.State.STARTED
            }
        }

        // Notisåtgärderna går till aktivitetens befintliga vägar
        // (samma som SPARA-/STOPPA-knapparna). Handlers sätts av
        // MainActivity; de lever så länge processen gör det, även
        // om aktiviteten förstörts i bakgrunden.
        @Volatile
        var saveHandler: (() -> Unit)? = null

        @Volatile
        var stopHandler: (() -> Unit)? = null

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
