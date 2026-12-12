package com.example.videodownloader.service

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
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.videodownloader.MainActivity
import com.example.videodownloader.R
import com.example.videodownloader.data.DownloadRepository
import com.example.videodownloader.model.DownloadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service that hosts the yt-dlp call so the download survives
 * the user leaving the app (blueprint F3 + section 9 / step 7).
 *
 * Manifest declares `foregroundServiceType="dataSync"` — that is the correct
 * type for a file download under Android 14's stricter foreground-service
 * rules. We call `startForeground(id, n, FOREGROUND_SERVICE_TYPE_DATA_SYNC)`
 * so the typed permission kicks in.
 *
 * State is observed from [DownloadRepository.state]; when the state reaches
 * a terminal one (Idle / Success / Error) the service stops itself.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Cancel action comes from the notification's "Cancel" button.
        if (intent?.action == ACTION_CANCEL) {
            DownloadRepository.cancel()
            stopForegroundCompat()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val url = intent?.getStringExtra(EXTRA_URL)
        if (url == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (DownloadRepository.isBusy()) {
            Log.w(TAG, "Service already running a download; ignoring duplicate start")
            return START_NOT_STICKY
        }

        startForegroundWithType(buildNotification("Starting…", 0))
        DownloadRepository.startDownload(applicationContext, url)

        observerJob?.cancel()
        observerJob = scope.launch {
            DownloadRepository.state.collectLatest { state ->
                handleState(state)
            }
        }
        return START_NOT_STICKY
    }

    private fun handleState(state: DownloadState) {
        when (state) {
            is DownloadState.Idle -> {
                stopForegroundCompat()
                stopSelf()
            }
            is DownloadState.Success -> {
                postResultNotification("Saved to ${state.relativePath}/${state.displayName}")
                stopForegroundCompat()
                stopSelf()
            }
            is DownloadState.Error -> {
                postResultNotification(state.message)
                stopForegroundCompat()
                stopSelf()
            }
            is DownloadState.Fetching ->
                updateNotification(state)
            is DownloadState.Downloading ->
                updateNotification(state)
            is DownloadState.Saving ->
                updateNotification(state)
        }
    }

    private fun postResultNotification(text: String) {
        ensureChannel()
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setAutoCancel(true)
            .setOngoing(false)
            .setContentIntent(openIntent)
            .build()
        runCatching { nm.notify(RESULT_NOTIF_ID, notification) }
            .onFailure { Log.w(TAG, "result notify failed: ${it.message}") }
    }

    // --- Notification -----------------------------------------------------

    private fun buildNotification(text: String, percent: Int): Notification {
        ensureChannel()
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setProgress(100, percent, percent <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.cancel), cancelIntent)
            .build()
    }

    private fun updateNotification(state: DownloadState) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val (text, pct) = when (state) {
            is DownloadState.Fetching -> "Fetching info…" to 0
            is DownloadState.Downloading -> "Downloading… ${state.percent}%" to state.percent
            is DownloadState.Saving -> "Saving…" to 100
            is DownloadState.Success -> "Saved to Download/Download Videos" to 100
            is DownloadState.Error -> state.message to 0
            DownloadState.Idle -> "Idle" to 0
        }
        // POST_NOTIFICATIONS may be denied on Android 13+; the download still
        // works, so a SecurityException here is logged but not fatal.
        runCatching { nm.notify(NOTIF_ID, buildNotification(text, pct)) }
            .onFailure { Log.w(TAG, "notify failed: ${it.message}") }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Downloads",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Progress for in-progress video downloads"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        observerJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "DownloadService"
        private const val CHANNEL_ID = "video_dl_downloads"
        private const val NOTIF_ID = 4242
        private const val RESULT_NOTIF_ID = 4243
        const val EXTRA_URL = "extra_url"
        const val ACTION_CANCEL = "com.example.videodownloader.CANCEL"

        /** Convenience for callers: start the service with a URL. */
        fun start(context: Context, url: String) {
            val intent = Intent(context, DownloadService::class.java)
                .putExtra(EXTRA_URL, url)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
