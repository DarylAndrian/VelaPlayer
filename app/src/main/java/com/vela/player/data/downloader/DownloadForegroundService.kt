package com.vela.player.data.downloader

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
import com.vela.player.MainActivity
import com.vela.player.R
import com.vela.player.VelaPlayerApp
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground service keeping yt-dlp / ffmpeg / OkHttp downloads alive reliably
 * while displaying live progress in the Android notification shade.
 */
class DownloadForegroundService : Service() {

    private var lastStartId: Int = 0
    private val lastNotifyAtMs = ConcurrentHashMap<String, Long>()

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val jobId = intent?.getStringExtra(EXTRA_JOB_ID)
        val initialNotification = buildNotification(
            title = "VelaPlayer Download",
            subtitle = "Preparing download...",
            progress = 0,
            indeterminate = true,
            ongoing = true
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        if (jobId != null) {
            val repo = (application as VelaPlayerApp).downloadRepository
            repo.executeJob(
                jobId = jobId,
                onProgressNotify = { job -> notifyJob(job, force = false) },
                onAllIdle = {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(lastStartId)
                }
            )
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notifyJob(job: DownloadJob, force: Boolean) {
        val now = System.currentTimeMillis()
        val terminal = job.status == DownloadStatus.COMPLETED || job.status == DownloadStatus.FAILED
        if (!force && !terminal) {
            val last = lastNotifyAtMs[job.id] ?: 0L
            if (now - last < NOTIFY_THROTTLE_MS) return
        }
        lastNotifyAtMs[job.id] = now

        val nm = getSystemService(NotificationManager::class.java) ?: return
        val notificationId = jobNotificationId(job.id)
        nm.notify(
            notificationId,
            buildNotification(
                title = job.title,
                subtitle = "${job.choice.label} • ${job.statusDetail}",
                progress = job.progress.toInt().coerceIn(0, 100),
                indeterminate = job.status == DownloadStatus.QUEUED || job.status == DownloadStatus.MERGING,
                ongoing = !terminal
            )
        )
        if (terminal) {
            nm.notify(
                jobNotificationId(job.id) + 0x2000,
                buildNotification(
                    title = job.title,
                    subtitle = if (job.status == DownloadStatus.COMPLETED) {
                        "Download finished"
                    } else {
                        job.statusDetail
                    },
                    progress = 100,
                    indeterminate = false,
                    ongoing = false
                )
            )
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.download_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.download_channel_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(
        title: String,
        subtitle: String,
        progress: Int,
        indeterminate: Boolean,
        ongoing: Boolean
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_vela)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setAutoCancel(!ongoing)
            .setProgress(if (ongoing) 100 else 0, progress, indeterminate && ongoing)
            .setContentIntent(openIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "vela_downloads"
        private const val NOTIFICATION_ID = 4101
        private const val EXTRA_JOB_ID = "extra_job_id"
        private const val NOTIFY_THROTTLE_MS = 1_000L

        fun jobNotificationId(jobId: String): Int = 4200 + (jobId.hashCode() and 0x0FFF)

        fun startForJob(context: Context, jobId: String) {
            val intent = Intent(context, DownloadForegroundService::class.java)
                .putExtra(EXTRA_JOB_ID, jobId)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
