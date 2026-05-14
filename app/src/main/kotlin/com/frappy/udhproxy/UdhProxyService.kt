package com.frappy.udhproxy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

class UdhProxyService : Service() {

    companion object {
        const val ACTION_START = "com.frappy.udhproxy.START"
        const val ACTION_STOP = "com.frappy.udhproxy.STOP"
        const val EXTRA_PORT = "port"
        private const val CHANNEL_ID = "udh_proxy"
        private const val NOTIF_ID = 54321

        fun start(ctx: Context, port: Int = UdhProxy.DEFAULT_PORT) {
            val i = Intent(ctx, UdhProxyService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_PORT, port)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
            else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            ctx.startService(
                Intent(ctx, UdhProxyService::class.java).setAction(ACTION_STOP)
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                UdhProxy.stop()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                } else {
                    @Suppress("DEPRECATION") stopForeground(true)
                }
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val port = intent?.getIntExtra(EXTRA_PORT, UdhProxy.DEFAULT_PORT)
                    ?: UdhProxy.DEFAULT_PORT
                ensureChannel()
                startForeground(NOTIF_ID, buildNotification(port))
                UdhProxy.start(port)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        UdhProxy.stop()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "UDH proxy",
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        }
    }

    private fun buildNotification(port: Int): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), flags
        )
        val stopPi = PendingIntent.getService(
            this, 1,
            Intent(this, UdhProxyService::class.java).setAction(ACTION_STOP),
            flags,
        )
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        b.setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("UDH proxy active")
            .setContentText("127.0.0.1:$port  ·  forged: ${UdhProxy.forged.get()}")
            .setOngoing(true)
            .setContentIntent(pi)
            .addAction(0, "Stop", stopPi)
        return b.build()
    }
}
