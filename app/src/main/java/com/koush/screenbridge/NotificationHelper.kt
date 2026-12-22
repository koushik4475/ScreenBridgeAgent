package com.koush.screenbridge

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object NotificationHelper {
    const val CHANNEL_PAIRING = "screenbridge_pairing_v2"
    const val CHANNEL_UPDATES = "screenbridge_updates"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val soundUri = Uri.parse("android.resource://${context.packageName}/${R.raw.calm_chime}")
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val pairing = NotificationChannel(
            CHANNEL_PAIRING,
            "Connection requests",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerts with a calm 2s chime when a device requests access."
            enableVibration(true)
            setSound(soundUri, audioAttrs)
        }
        val updates = NotificationChannel(
            CHANNEL_UPDATES,
            "App updates",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Notifies when a new ScreenBridge Agent APK is available."
        }
        nm.createNotificationChannel(pairing)
        nm.createNotificationChannel(updates)
    }

    private fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    fun showPairingRequestNotification(context: Context, request: PendingRequest) {
        ensureChannels(context)
        CalmSound.play(context)
        if (!canNotify(context)) return

        val notifId = request.requestId.hashCode() and 0x7FFFFFFF

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("pending_request_id", request.requestId)
        }
        val openPending = PendingIntent.getActivity(
            context,
            notifId,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val allowIntent = Intent(context, PairingActionReceiver::class.java).apply {
            action = PairingActionReceiver.ACTION_ALLOW_ONCE
            putExtra(PairingActionReceiver.EXTRA_REQUEST_ID, request.requestId)
            putExtra(PairingActionReceiver.EXTRA_NOTIF_ID, notifId)
        }
        val allowPending = PendingIntent.getBroadcast(
            context,
            notifId + 1,
            allowIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val denyIntent = Intent(context, PairingActionReceiver::class.java).apply {
            action = PairingActionReceiver.ACTION_DENY
            putExtra(PairingActionReceiver.EXTRA_REQUEST_ID, request.requestId)
            putExtra(PairingActionReceiver.EXTRA_NOTIF_ID, notifId)
        }
        val denyPending = PendingIntent.getBroadcast(
            context,
            notifId + 2,
            denyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_PAIRING)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Connection request")
            .setContentText("${request.clientName} (${request.clientIp}) wants to connect")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000L)
            .setContentIntent(openPending)
            .addAction(0, "Allow Once", allowPending)
            .addAction(0, "Deny", denyPending)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(notifId, notif)
        } catch (_: SecurityException) {
        }
    }

    fun cancelNotification(context: Context, requestId: String) {
        val notifId = requestId.hashCode() and 0x7FFFFFFF
        NotificationManagerCompat.from(context).cancel(notifId)
    }

    fun showUpdateNotification(context: Context, info: UpdateInfo) {
        ensureChannels(context)
        if (!canNotify(context)) return

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            9001,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_UPDATES)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("ScreenBridge update available (${info.latestTag})")
            .setContentText("Tap to download the latest APK release.")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(9001, notif)
        } catch (_: SecurityException) {
        }
    }
}
