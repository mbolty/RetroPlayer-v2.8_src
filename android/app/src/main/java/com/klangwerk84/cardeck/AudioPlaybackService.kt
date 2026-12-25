package com.klangwerk84.cardeck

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
import android.support.v4.media.session.MediaSessionCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat as MediaNotificationCompat

/**
 * Servicio en primer plano (Foreground Service) para reproducción de audio en el autorradio.
 *
 * Mantiene el proceso protegido frente al ahorro de energía de Android cuando la pantalla está
 * apagada o el usuario abre otra app (por ejemplo Google Maps / Waze), mostrando en la
 * notificación el título y artista reales vinculados al MediaSession del volante.
 */
class AudioPlaybackService : Service() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Reproducción de Audio",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Mantiene el reproductor activo en segundo plano durante la conducción"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(this, 0, openAppIntent, pendingFlags)

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(currentNotificationTitle)
            .setContentText(currentNotificationSubtitle)
            .setSmallIcon(R.drawable.ic_notification_cassette)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        activeSessionToken?.let { token ->
            builder.setStyle(
                MediaNotificationCompat.MediaStyle()
                    .setMediaSession(token)
            )
        }

        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "klangwerk84_playback"
        private const val NOTIFICATION_ID = 1984

        @Volatile
        var activeSessionToken: MediaSessionCompat.Token? = null
        @Volatile
        var currentNotificationTitle: String = "80sPlayer"
        @Volatile
        var currentNotificationSubtitle: String = "Deck retro listo"
    }
}
