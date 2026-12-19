package com.vela.player.player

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
import com.vela.player.R
import com.vela.player.ui.player.PlayerActivity

/**
 * Keeps playback alive after the phone lock button turns the screen off.
 * The player itself stays in [PlayerActivity]; this service only holds the
 * media-playback foreground exemption and the lock-screen notification.
 */
class PlaybackForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> PlayerActivity.dispatchPlaybackAction(PlayerActivity.ACTION_TOGGLE)
            ACTION_STOP -> {
                PlayerActivity.dispatchPlaybackAction(PlayerActivity.ACTION_STOP)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val title = intent?.getStringExtra(EXTRA_TITLE) ?: currentTitle
        val playing = intent?.getBooleanExtra(EXTRA_PLAYING, currentPlaying) ?: currentPlaying
        currentTitle = title
        currentPlaying = playing

        val notification = buildNotification(title, playing)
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

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.playback_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.playback_channel_desc)
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification(title: String, playing: Boolean): Notification {
        val openPlayer = PendingIntent.getActivity(
            this,
            0,
            Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggle = PendingIntent.getService(
            this,
            1,
            Intent(this, PlaybackForegroundService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this,
            2,
            Intent(this, PlaybackForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_vela)
            .setContentTitle(title)
            .setContentText(if (playing) "Playing" else "Paused")
            .setContentIntent(openPlayer)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (playing) R.drawable.ic_pip_pause else R.drawable.ic_pip_play,
                if (playing) getString(R.string.pip_action_pause) else getString(R.string.pip_action_play),
                toggle
            )
            .addAction(R.drawable.ic_pip_pause, "Stop", stop)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "vela_playback"
        private const val NOTIFICATION_ID = 4102
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_PLAYING = "extra_playing"
        private const val ACTION_TOGGLE = "com.vela.player.PLAYBACK_TOGGLE"
        private const val ACTION_STOP = "com.vela.player.PLAYBACK_STOP"

        @Volatile private var currentTitle: String = "VelaPlayer"
        @Volatile private var currentPlaying: Boolean = true

        fun start(context: Context, title: String, playing: Boolean) {
            val intent = Intent(context, PlaybackForegroundService::class.java)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_PLAYING, playing)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PlaybackForegroundService::class.java))
        }
    }
}
