// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.remoteplay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.automatest.chaosvr.R
import java.lang.ref.WeakReference

/**
 * Android 14+ Foreground Service for single-app MediaProjection capture.
 * Declares foregroundServiceType="mediaProjection" ONLY — zero RECORD_AUDIO (COPPA ADR-019).
 */
class RemotePlayProjectionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            onServiceReadyRef = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        val cb = onServiceReadyRef?.get()
        onServiceReadyRef = null
        cb?.invoke()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        onServiceReadyRef = null
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val chan = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.console_notif_channel),
            NotificationManager.IMPORTANCE_LOW,
        )
        nm.createNotificationChannel(chan)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.console_notif_title))
            .setContentText(getString(R.string.console_notif_text))
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "chaos_vr_console_projection"
        const val NOTIF_ID = 4109
        const val ACTION_START = "org.automatest.chaosvr.action.START_PROJECTION"
        const val ACTION_STOP = "org.automatest.chaosvr.action.STOP_PROJECTION"
        @Volatile private var onServiceReadyRef: WeakReference<(() -> Unit)>? = null

        fun start(context: Context, onReady: (() -> Unit)? = null) {
            onServiceReadyRef = onReady?.let { WeakReference(it) }
            val intent = Intent(context, RemotePlayProjectionService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            onServiceReadyRef = null
            val intent = Intent(context, RemotePlayProjectionService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.startService(intent)
            } catch (_: Throwable) {
                try {
                    context.stopService(intent)
                } catch (_: Throwable) {
                }
            }
        }
    }
}
