// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * The generic `specialUse` foreground service.
 *
 * It keeps the process from being treated as idle while the app is in the
 * background. It is **not** a resurrection mechanism: the OS may still kill the
 * process for memory pressure or a user force-stop, and the service is declared
 * `START_NOT_STICKY` because restarting it would not restore a consumer's
 * session state. Consumers must reconnect honestly after process death.
 */
class ForegroundKeeperService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        ForegroundKeeper.createChannel(manager, this)
        val title = intent?.getStringExtra(EXTRA_TITLE)
            ?.takeIf { it.isNotBlank() }
            ?: getString(R.string.sure_foreground_default_title)
        val text = intent?.getStringExtra(EXTRA_TEXT)
            ?.takeIf { it.isNotBlank() }
            ?: getString(R.string.sure_foreground_default_text)
        val notification = buildNotification(title, text)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, ForegroundKeeper.NOTIFICATION_ID, notification, type)
        } catch (_: SecurityException) {
            // The notification or special-use permission was revoked between
            // the caller's check and service start. Stop instead of crashing.
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun buildNotification(title: String, text: String): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val contentIntent = launch?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val builder = NotificationCompat.Builder(this, ForegroundKeeper.CHANNEL_ID)
            .setSmallIcon(R.drawable.sure_notification_icon)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (contentIntent != null) builder.setContentIntent(contentIntent)
        return builder.build()
    }

    companion object {
        const val EXTRA_TITLE = "com.shingwong.sure.android.extra.FOREGROUND_TITLE"
        const val EXTRA_TEXT = "com.shingwong.sure.android.extra.FOREGROUND_TEXT"
    }
}

/** Thin, explicit control surface for the generic foreground service. */
class ForegroundKeeper(private val context: Context) {
    private val appContext = context.applicationContext

    fun notificationPermissionGranted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun start(title: String, text: String): Map<String, Any?> {
        if (title.isBlank() || text.isBlank()) {
            throw BridgeException(BridgeErrors.FOREGROUND, "a notification title and text are required")
        }
        if (!notificationPermissionGranted()) {
            throw BridgeException(
                BridgeErrors.FOREGROUND,
                "notification permission is required before starting the foreground service",
            )
        }
        createChannel(appContext.getSystemService(NotificationManager::class.java), appContext)
        val intent = Intent(appContext, ForegroundKeeperService::class.java).apply {
            putExtra(ForegroundKeeperService.EXTRA_TITLE, title)
            putExtra(ForegroundKeeperService.EXTRA_TEXT, text)
        }
        try {
            ContextCompat.startForegroundService(appContext, intent)
        } catch (_: IllegalStateException) {
            throw BridgeException(BridgeErrors.FOREGROUND, "foreground service could not be started")
        } catch (_: SecurityException) {
            throw BridgeException(BridgeErrors.FOREGROUND, "foreground service permission is missing")
        }
        return BridgeJson.obj("started" to true, "notificationId" to NOTIFICATION_ID)
    }

    fun stop(): Map<String, Any?> {
        appContext.stopService(Intent(appContext, ForegroundKeeperService::class.java))
        NotificationManagerCompat.from(appContext).cancel(NOTIFICATION_ID)
        return BridgeJson.obj("stopped" to true)
    }

    companion object {
        const val CHANNEL_ID = "sure.foreground"
        const val NOTIFICATION_ID = 0x53555245 // "SURE"

        fun createChannel(manager: NotificationManager?, context: Context) {
            if (manager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.sure_foreground_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.sure_foreground_channel_description)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannel(channel)
        }
    }
}

/** Bridge adapter for `lifecycle` (`fgsStart`, `fgsStop`). */
class ForegroundHandler(context: Context) : AsyncPortHandler("lifecycle") {
    private val keeper = ForegroundKeeper(context)

    override fun handle(op: String, params: Map<String, Any?>): Any? {
        return when (op) {
            "fgsStart" -> {
                val title = BridgeJson.string(params["title"])
                    ?: throw BridgeException(BridgeErrors.FOREGROUND, "title is required")
                val text = BridgeJson.string(params["text"])
                    ?: throw BridgeException(BridgeErrors.FOREGROUND, "text is required")
                keeper.start(title, text)
            }
            "fgsStop" -> keeper.stop()
            else -> throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "unsupported lifecycle operation")
        }
    }
}
