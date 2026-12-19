package com.amandhakar.appstore

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * "Tap to install" for an update an AI agent started. Android doesn't let an app in the background
 * open a screen, so Android's own install confirm screen may not appear by itself; this notification
 * opens it. Nothing installs until the person taps Install on Android's screen.
 */
object AgentInstallNotice {
    private const val CHANNEL_ID = "agent_installs"
    private const val TAG = "agent-install"

    fun show(context: Context, sessionId: Int, appName: String, confirm: Intent) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val channel = NotificationChannel(CHANNEL_ID, "Updates started by AI agents", NotificationManager.IMPORTANCE_HIGH)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open = PendingIntent.getActivity(
            context,
            sessionId,
            confirm,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Tap to install the $appName update")
            .setContentText("An AI agent downloaded it. Android asks before installing.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(TAG, sessionId, notification)
    }

    fun cancel(context: Context, sessionId: Int) {
        NotificationManagerCompat.from(context).cancel(TAG, sessionId)
    }
}
