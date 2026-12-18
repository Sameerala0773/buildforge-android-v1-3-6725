package com.buildforge.app.service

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
import com.buildforge.app.core.AppPrefs
import com.buildforge.app.core.GitHubApiClient
import com.buildforge.app.core.SecureTokenStore
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class BuildWatchService : Service() {

    private data class WatchHandle(
        val runId: Long,
        val cancelled: AtomicBoolean
    )

    private val watchers = ConcurrentHashMap<String, WatchHandle>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_WATCH) {
            cancelAllWatchers()
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        val owner = intent?.getStringExtra(EXTRA_OWNER).orEmpty()
        val repo = intent?.getStringExtra(EXTRA_REPO).orEmpty()
        val runId = intent?.getLongExtra(EXTRA_RUN_ID, 0L) ?: 0L

        ensureChannels()
        val ongoingNotification = buildOngoingNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID_WATCH,
                ongoingNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIF_ID_WATCH, ongoingNotification)
        }

        if (owner.isEmpty() || repo.isEmpty() || runId <= 0L) {
            if (watchers.isEmpty()) {
                stopForegroundCompat()
                stopSelf()
            }
            return START_NOT_STICKY
        }

        val key = "$owner/$repo#$runId"
        val existing = watchers[key]
        if (existing != null && !existing.cancelled.get()) {
            return START_NOT_STICKY
        }

        val handle = WatchHandle(runId, AtomicBoolean(false))
        watchers[key] = handle

        Thread {
            try {
                pollRunUntilDone(owner, repo, runId, handle)
            } finally {
                if (watchers[key] === handle) {
                    watchers.remove(key)
                }
                if (watchers.isEmpty()) {
                    stopForegroundCompat()
                    stopSelf()
                }
            }
        }.start()

        return START_NOT_STICKY
    }

    private fun pollRunUntilDone(owner: String, repo: String, runId: Long, handle: WatchHandle) {
        val deadline = System.currentTimeMillis() + MAX_WATCH_MS
        while (!handle.cancelled.get() && System.currentTimeMillis() < deadline) {
            val token = SecureTokenStore.getToken(applicationContext)
            if (token.isNullOrEmpty()) return
            try {
                val url = "https://api.github.com/repos/$owner/$repo/actions/runs/$runId"
                val (code, body) = GitHubApiClient.get(url, token)
                if (code == 401 || code == 404) return
                if (code in 200..299) {
                    val json = JSONObject(body)
                    val status = json.optString("status")
                    if (status == "completed") {
                        val conclusion = json.optString("conclusion", "failure")
                        if (!handle.cancelled.get()) {
                            notifyFinished(owner, repo, runId, conclusion)
                        }
                        return
                    }
                }
            } catch (_: Throwable) {
            }

            var remaining = POLL_INTERVAL_MS
            while (remaining > 0L) {
                if (handle.cancelled.get()) return
                val step = minOf(remaining, 500L)
                try {
                    Thread.sleep(step)
                } catch (_: InterruptedException) {
                    return
                }
                remaining -= step
            }
        }
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val isEn = AppPrefs.getLang(this) == "en"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val watchChannel = NotificationChannel(
            CHANNEL_WATCH,
            if (isEn) "Build tracking" else "متابعة البناء",
            NotificationManager.IMPORTANCE_LOW
        )
        val doneChannel = NotificationChannel(
            CHANNEL_DONE,
            if (isEn) "Build finished" else "انتهاء البناء",
            NotificationManager.IMPORTANCE_DEFAULT
        )
        nm.createNotificationChannel(watchChannel)
        nm.createNotificationChannel(doneChannel)
    }

    private fun buildOngoingNotification(): Notification {
        val isEn = AppPrefs.getLang(this) == "en"
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pi = launchIntent?.let {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            PendingIntent.getActivity(this, 0, it, flags)
        }
        return NotificationCompat.Builder(this, CHANNEL_WATCH)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("BuildForge")
            .setContentText(if (isEn) "Tracking GitHub Actions build…" else "جارٍ متابعة البناء…")
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    private fun notifyFinished(owner: String, repo: String, runId: Long, conclusion: String) {
        ensureChannels()
        val isEn = AppPrefs.getLang(this) == "en"
        val resultText = when (conclusion) {
            "success" -> if (isEn) "Succeeded" else "نجح"
            "cancelled" -> if (isEn) "Cancelled" else "أُلغي"
            else -> if (isEn) "Failed" else "فشل"
        }
        val title = if (isEn) "Build finished" else "انتهى البناء"
        val body = if (isEn) {
            "Repository: $repo • Result: $resultText"
        } else {
            "المستودع: $repo • النتيجة: $resultText"
        }

        val notif = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify("$owner/$repo#$runId".hashCode(), notif)
    }

    private fun cancelAllWatchers() {
        watchers.values.forEach { it.cancelled.set(true) }
        watchers.clear()
    }

    private fun stopForegroundCompat() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
    }

    override fun onDestroy() {
        cancelAllWatchers()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP_WATCH = "com.buildforge.app.STOP_WATCH"
        private const val EXTRA_OWNER = "owner"
        private const val EXTRA_REPO = "repo"
        private const val EXTRA_RUN_ID = "runId"
        private const val CHANNEL_WATCH = "buildforge_build_watch"
        private const val CHANNEL_DONE = "buildforge_build_done"
        private const val NOTIF_ID_WATCH = 7101
        private const val POLL_INTERVAL_MS = 8_000L
        private const val MAX_WATCH_MS = 2_700_000L

        fun start(context: Context, owner: String, repo: String, runId: Long) {
            val intent = Intent(context, BuildWatchService::class.java).apply {
                putExtra(EXTRA_OWNER, owner)
                putExtra(EXTRA_REPO, repo)
                putExtra(EXTRA_RUN_ID, runId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, BuildWatchService::class.java).apply {
                action = ACTION_STOP_WATCH
            }
            try {
                context.startService(intent)
            } catch (_: Throwable) {
            }
        }
    }
}
