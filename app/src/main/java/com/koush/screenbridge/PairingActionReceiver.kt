package com.koush.screenbridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat

class PairingActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val requestId = intent.getStringExtra(EXTRA_REQUEST_ID) ?: return
        val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, -1)
        val manager = PairingManager.getInstance(context)

        when (intent.action) {
            ACTION_ALLOW_ONCE -> manager.approveRequest(requestId, persistent = false)
            ACTION_ALLOW_ALWAYS -> manager.approveRequest(requestId, persistent = true)
            ACTION_DENY -> manager.denyRequest(requestId)
        }
        if (notifId >= 0) {
            NotificationManagerCompat.from(context).cancel(notifId)
        }
    }

    companion object {
        const val ACTION_ALLOW_ONCE = "com.koush.screenbridge.ACTION_ALLOW_ONCE"
        const val ACTION_ALLOW_ALWAYS = "com.koush.screenbridge.ACTION_ALLOW_ALWAYS"
        const val ACTION_DENY = "com.koush.screenbridge.ACTION_DENY"
        const val EXTRA_REQUEST_ID = "extra_request_id"
        const val EXTRA_NOTIF_ID = "extra_notif_id"
    }
}
