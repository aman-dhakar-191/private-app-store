package com.amandhakar.appstore

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Also the "Tap to install" notification for the store's own installs, when Android wants an answer while the store
 * is in the background.
 *
 * The one notification for an update an AI agent started, kept per app and changed in place: first the download
 * with a progress bar, percentage and size (an Android 16 Live Update where the phone allows it), then
 * "Downloaded" or "Couldn't download", then "Tap to install". Android doesn't let an app in the background open a
 * screen, so Android's own install confirm screen may not appear by itself; the last step opens it. Nothing
 * installs until the person taps Install on Android's screen.
 */
object AgentInstallNotice {
    private const val CHANNEL_ID = "agent_installs"
    private const val PROGRESS_CHANNEL_ID = "agent_install_progress"
    private const val OWN_CHANNEL_ID = "installs_waiting"
    private const val TAG = "agent-install"

    /** Android 16 extras, by name, so they work without a newer compile SDK. */
    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    private const val EXTRA_SHORT_CRITICAL_TEXT = "android.shortCriticalText"

    /** Same id for every step of one app's update, so each step replaces the last. */
    private fun id(pkg: String?, sessionId: Int): Int = pkg?.hashCode() ?: sessionId

    private fun allowed(context: Context): Boolean =
        !(
            Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            )

    private fun channels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Updates started by AI agents", NotificationManager.IMPORTANCE_HIGH),
        )
        manager.createNotificationChannel(
            NotificationChannel(OWN_CHANNEL_ID, "Waiting for you to install", NotificationManager.IMPORTANCE_HIGH),
        )
        manager.createNotificationChannel(
            NotificationChannel(PROGRESS_CHANNEL_ID, "AI agent update progress", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Download progress of updates started by AI agents"
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    private fun openStore(context: Context, pkg: String): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        return PendingIntent.getActivity(
            context,
            pkg.hashCode(),
            launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun post(context: Context, pkg: String?, sessionId: Int, builder: NotificationCompat.Builder) {
        if (!allowed(context)) return
        try {
            NotificationManagerCompat.from(context).notify(TAG, id(pkg, sessionId), builder.build())
        } catch (e: SecurityException) {
            // Notifications were turned off between the check and the post: nothing to show.
        }
    }

    /** The download's progress. [total] is 0 when the size isn't known: the bar then just keeps moving. */
    fun downloading(context: Context, pkg: String, appName: String, version: String, done: Long, total: Long) {
        if (!allowed(context)) return
        channels(context)
        val percent = AgentProgressText.percent(done, total)
        val builder = NotificationCompat.Builder(context, PROGRESS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(AgentProgressText.downloadingTitle(appName, version))
            .setContentText(AgentProgressText.progress(done, total))
            .setProgress(100, percent ?: 0, percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .addExtras(
                Bundle().apply {
                    putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
                    putString(EXTRA_SHORT_CRITICAL_TEXT, AgentProgressText.chip(done, total))
                },
            )
        openStore(context, pkg)?.let { builder.setContentIntent(it) }
        post(context, pkg, 0, builder)
    }

    /** The download finished and was checked; Android's install screen comes next. */
    fun downloaded(context: Context, pkg: String, appName: String, version: String, size: Long) {
        if (!allowed(context)) return
        channels(context)
        val builder = NotificationCompat.Builder(context, PROGRESS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(AgentProgressText.downloadedTitle(appName, version))
            .setContentText(AgentProgressText.downloadedText(size))
            .setProgress(100, 100, false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        openStore(context, pkg)?.let { builder.setContentIntent(it) }
        post(context, pkg, 0, builder)
    }

    /** The download (or its checksum check) failed; nothing was installed. */
    fun failed(context: Context, pkg: String, appName: String, version: String, reason: String) {
        if (!allowed(context)) return
        channels(context)
        val builder = NotificationCompat.Builder(context, PROGRESS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(AgentProgressText.failedTitle(appName, version))
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setAutoCancel(true)
        openStore(context, pkg)?.let { builder.setContentIntent(it) }
        post(context, pkg, 0, builder)
    }

    /** "Tap to install": opens Android's confirm screen. Replaces the progress notification of [pkg]. */
    fun show(context: Context, pkg: String?, sessionId: Int, appName: String, confirm: Intent, byAgent: Boolean) {
        if (!allowed(context)) return
        channels(context)
        val open = PendingIntent.getActivity(
            context,
            sessionId,
            confirm,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, if (byAgent) CHANNEL_ID else OWN_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (byAgent) "Tap to install the $appName update" else "Tap to install $appName")
            .setContentText(
                if (byAgent) "An AI agent downloaded it. Android asks before installing." else "It's downloaded and ready.",
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setContentIntent(open)
            .setAutoCancel(true)
        post(context, pkg, sessionId, builder)
    }

    fun cancel(context: Context, pkg: String?, sessionId: Int) {
        NotificationManagerCompat.from(context).cancel(TAG, id(pkg, sessionId))
    }
}

/** Words for the agent update notification. Free of Android calls so it can be unit tested. */
object AgentProgressText {
    fun downloadingTitle(app: String, version: String) = "Downloading $app $version"
    fun downloadedTitle(app: String, version: String) = "Downloaded $app $version"
    fun failedTitle(app: String, version: String) = "Couldn't download $app $version"

    /** 0..100 while the size is known, else null. */
    fun percent(done: Long, total: Long): Int? =
        if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else null

    /** "3.2 of 7.4 MB · 43%", or "3.2 MB" when the size isn't known. */
    fun progress(done: Long, total: Long): String = when {
        total > 0 -> DownloadText.line(DownloadState.Downloading(done, total)).removePrefix("Downloading \u00b7 ")
        done > 0 -> DownloadText.size(done)
        else -> "Starting download\u2026"
    }

    /** The few characters a Live Update shows in the status bar chip: "43%", or the size so far. */
    fun chip(done: Long, total: Long): String = percent(done, total)?.let { "$it%" } ?: DownloadText.size(done)

    fun downloadedText(size: Long): String =
        (if (size > 0) "${DownloadText.size(size)} \u00b7 " else "") + "Opening Android's install screen"
}

/**
 * Limits how often a download's notification changes: Android drops updates that come too fast, and each one
 * costs battery. A change is posted when the percentage moves (or, with no known size, the bytes do) and at
 * least [intervalMs] have passed since the last, and always for the first one and for reaching 100%.
 */
class ProgressThrottle(private val intervalMs: Long = 750) {
    private var lastAt = 0L
    private var lastKey: Long? = null

    fun shouldPost(now: Long, done: Long, total: Long): Boolean {
        val percent = AgentProgressText.percent(done, total)
        val key = percent?.toLong() ?: done
        val previous = lastKey
        val post = when {
            previous == null -> true
            key == previous -> false
            percent == 100 -> true
            else -> now - lastAt >= intervalMs
        }
        if (post) {
            lastAt = now
            lastKey = key
        }
        return post
    }
}
