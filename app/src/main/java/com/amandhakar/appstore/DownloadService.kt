package com.amandhakar.appstore

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps downloads running after the store leaves the screen: without a foreground service some
 * phones (Xiaomi's HyperOS among them) cut a background app's connection within seconds.
 * [hold] one for as long as a download, or a run of them, lasts, and close it afterwards.
 */
object DownloadKeeper {
    private class Entry(val label: String?, var done: Long = 0, var total: Long = 0)

    /** One thing that needs the store kept running. Closing it twice does nothing. */
    class Hold internal constructor(private val context: Context, private val key: Any) : AutoCloseable {
        fun progress(done: Long, total: Long) = DownloadKeeper.progress(context, key, done, total)
        override fun close() = DownloadKeeper.release(context, key)
    }

    private val entries = LinkedHashMap<Any, Entry>()
    private var service: DownloadService? = null
    private var lastStartId = 0
    private val throttle = HashMap<Any, ProgressThrottle>()

    /**
     * Call while the store is on screen: Android won't let the service start from the background.
     * [label] is the app being downloaded, null for a run of several (Update all).
     */
    @Synchronized
    fun hold(context: Context, label: String?): Hold {
        val app = context.applicationContext
        val key = Any()
        entries[key] = Entry(label)
        try {
            ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        } catch (e: RuntimeException) {
            // Not allowed just now (an agent's update with the store closed): the download still
            // runs, and picks up where it left off if the connection drops.
            Log.w("DownloadKeeper", "Couldn't start the download service", e)
        }
        return Hold(app, key)
    }

    @Synchronized
    private fun progress(context: Context, key: Any, done: Long, total: Long) {
        val entry = entries[key] ?: return
        entry.done = done
        entry.total = total
        if (service != null && throttle.getOrPut(key) { ProgressThrottle() }.shouldPost(System.currentTimeMillis(), done, total)) {
            post(context)
        }
    }

    @Synchronized
    private fun release(context: Context, key: Any) {
        if (entries.remove(key) == null) return
        throttle.remove(key)
        // Not started yet: it stops itself when it does (it has to call startForeground first).
        val running = service ?: return
        if (entries.isEmpty()) running.finish(lastStartId) else post(context)
    }

    @Synchronized
    internal fun started(started: DownloadService, startId: Int) {
        service = started
        lastStartId = startId
        if (entries.isEmpty()) started.finish(startId)
    }

    @Synchronized
    internal fun destroyed(destroyed: DownloadService) {
        if (service === destroyed) service = null
    }

    @Synchronized
    internal fun notification(context: Context): Notification {
        val text = DownloadNoticeText.of(entries.values.mapNotNull { e -> e.label?.let { Triple(it, e.done, e.total) } })
        val percent = AgentProgressText.percent(text.done, text.total)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text.title)
            .setContentText(AgentProgressText.progress(text.done, text.total))
            .setProgress(100, percent ?: 0, percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            builder.setContentIntent(PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE))
        }
        return builder.build()
    }

    private fun post(context: Context) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification(context))
        } catch (e: SecurityException) {
            // Notifications were turned off between the check and the post: nothing to show.
        }
    }

    internal const val CHANNEL_ID = "downloads"
    internal const val NOTIFICATION_ID = 2
}

/** The download notification's title and totals. Free of Android calls so it can be unit tested. */
object DownloadNoticeText {
    data class Notice(val title: String, val done: Long, val total: Long)

    /** [downloads] are (app name, bytes done, bytes total). One unknown size makes the total unknown. */
    fun of(downloads: List<Triple<String, Long, Long>>): Notice {
        val title = when (downloads.size) {
            0 -> "Downloading"
            1 -> "Downloading ${downloads[0].first}"
            else -> "Downloading ${downloads.size} apps"
        }
        val total = if (downloads.any { it.third <= 0 }) 0L else downloads.sumOf { it.third }
        return Notice(title, downloads.sumOf { it.second }, total)
    }
}

/** The foreground service itself. It does no work: it only holds the store up while [DownloadKeeper] has something. */
class DownloadService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(DownloadKeeper.CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW),
        )
        try {
            ServiceCompat.startForeground(
                this,
                DownloadKeeper.NOTIFICATION_ID,
                DownloadKeeper.notification(this),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (e: RuntimeException) {
            Log.w("DownloadService", "Couldn't go to the foreground", e)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            // Keeps the download going with the screen off too.
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "appstore:download")
                .apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LIMIT_MS)
                }
        }
        DownloadKeeper.started(this, startId)
        return START_NOT_STICKY
    }

    internal fun finish(startId: Int) {
        // With a newer start on its way, this does nothing and that start takes over.
        if (stopSelfResult(startId)) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    /** Android 15 limits how long a data sync service may run. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        DownloadKeeper.destroyed(this)
        super.onDestroy()
    }

    private companion object {
        const val WAKE_LIMIT_MS = 30 * 60 * 1000L
    }
}
