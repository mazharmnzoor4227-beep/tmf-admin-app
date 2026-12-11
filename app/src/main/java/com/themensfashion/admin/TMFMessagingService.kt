package com.themensfashion.admin

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * FCM push (v1.0.2): receives new-order notifications and shows them
 * as system notifications. Tapping one opens the admin (MainActivity).
 *
 * The token is stored in SharedPreferences (same prefs file as the
 * biometric lock) so the web admin can read it via
 * TMFAdmin.getPushToken() and register this device in Supabase
 * (admin_devices) for server-side pushes.
 */
class TMFMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(MainActivity.KEY_FCM_TOKEN, token)
            .apply()
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        // Notification payload first; fall back to a data payload so a
        // data-only message still shows something.
        val title = remoteMessage.notification?.title
            ?: remoteMessage.data["title"]
            ?: "TMF Admin"
        val body = remoteMessage.notification?.body
            ?: remoteMessage.data["body"]
            ?: return

        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "New orders",
                NotificationManager.IMPORTANCE_HIGH
            )
            manager.createNotificationChannel(channel)
        }

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        // Unique id per message so two orders never overwrite each other.
        manager.notify(System.currentTimeMillis().toInt(), notification)
    }

    companion object {
        const val CHANNEL_ID = "tmf_orders"
    }
}
