package com.smartcast.mobile.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.smartcast.mobile.SmartCastMobileApp
import com.smartcast.mobile.ui.MainActivity

/**
 * Foreground Service keeping the Ktor HTTP 206 media server, WebSocket control channel,
 * `WifiLock`, and Share-Sheet URI grants alive even when the phone screen locks.
 */
class CastServerService : Service() {

    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val retainedUris = LinkedHashSet<Uri>()

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        acquireLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Retain ClipData URI read permissions inside the live service process
        intent?.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { retainedUris.add(it) }
            }
        }

        val controller = (application as SmartCastMobileApp).sessionController
        when (intent?.action) {
            ACTION_TOGGLE_PLAY_PAUSE -> controller.togglePlayPause()
            ACTION_NEXT -> controller.nextSlide()
            ACTION_STOP -> {
                controller.stopSession()
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val tvName = controller.state.value.connectedTvName ?: "TV"
        val isPlaying = controller.state.value.tvState.isPlaying
        val notification = buildNotification(tvName, isPlaying)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    private fun acquireLocks() {
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifiLock == null && wm != null) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "SmartCAST:CastWifiLock").apply {
                setReferenceCounted(false)
                runCatching { acquire() }
            }
        }

        val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (wakeLock == null && pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SmartCAST:CastWakeLock").apply {
                setReferenceCounted(false)
                runCatching { acquire(4L * 60 * 60 * 1000L) } // 4h max safety timeout
            }
        }
    }

    private fun releaseLocks() {
        wifiLock?.let { if (it.isHeld) runCatching { it.release() } }
        wifiLock = null
        wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
        wakeLock = null
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "SmartCAST Playback",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps local 4K casting active while screen is locked"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(tvName: String, isPlaying: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPauseIntent = actionPendingIntent(ACTION_TOGGLE_PLAY_PAUSE, 1)
        val nextIntent = actionPendingIntent(ACTION_NEXT, 2)
        val stopIntent = actionPendingIntent(ACTION_STOP, 3)

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle("Casting to $tvName")
            .setContentText(if (isPlaying) "Playing live over local Wi-Fi" else "Paused · Ready")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(
                Notification.Action.Builder(
                    null,
                    if (isPlaying) "Pause" else "Play",
                    playPauseIntent
                ).build()
            )
            .addAction(
                Notification.Action.Builder(null, "Next", nextIntent).build()
            )
            .addAction(
                Notification.Action.Builder(null, "Stop", stopIntent).build()
            )
            .build()
    }

    private fun actionPendingIntent(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, CastServerService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    override fun onDestroy() {
        retainedUris.clear()
        releaseLocks()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "smartcast_playback_channel"
        private const val NOTIFICATION_ID = 4042
        private const val ACTION_START = "com.smartcast.mobile.ACTION_START"
        private const val ACTION_TOGGLE_PLAY_PAUSE = "com.smartcast.mobile.ACTION_TOGGLE_PLAY_PAUSE"
        private const val ACTION_NEXT = "com.smartcast.mobile.ACTION_NEXT"
        private const val ACTION_STOP = "com.smartcast.mobile.ACTION_STOP"

        fun startServiceWithGrants(context: Context, uris: List<Uri>) {
            val intent = Intent(context, CastServerService::class.java).apply {
                action = ACTION_START
                attachClipData(uris)
            }
            context.startForegroundService(intent)
        }

        fun grantExtraUris(context: Context, uris: List<Uri>) {
            if (uris.isEmpty()) return
            val intent = Intent(context, CastServerService::class.java).apply {
                action = ACTION_START
                attachClipData(uris)
            }
            context.startForegroundService(intent)
        }

        fun stopService(context: Context) {
            runCatching { context.stopService(Intent(context, CastServerService::class.java)) }
        }

        private fun Intent.attachClipData(uris: List<Uri>) {
            if (uris.isEmpty()) return
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val first = ClipData.Item(uris.first())
            val clip = ClipData("SmartCastMedia", arrayOf("*/*"), first)
            for (i in 1 until uris.size) {
                clip.addItem(ClipData.Item(uris[i]))
            }
            clipData = clip
        }
    }
}
