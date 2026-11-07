package org.kryptopass.android.pairing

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
import androidx.core.content.ContextCompat
import org.kryptopass.android.MainActivity
import org.kryptopass.android.R

/**
 * What the user turns on to keep accepting their linked devices with the app closed. The visible
 * notification is the point: Android and the user both know the device is listening. It never
 * admits a new device, since pairing still takes an invitation and the SAS on screen.
 */
class HostingService : Service() {
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.hosting_channel_name), NotificationManager.IMPORTANCE_LOW),
        )
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification(), type)
            } else {
                startForeground(NOTIFICATION_ID, notification())
            }
        } catch (failure: RuntimeException) {
            // Android can refuse a restart from the background; the app starts it again when opened.
            android.util.Log.w("KryptoPassPairing", "Hosting service refused reason=${failure.javaClass.simpleName}")
            stopSelf()
            return
        }
        ConnectionOwner.get(this).setHostingKeepAlive(true)
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(getString(R.string.hosting_notification_title))
            .setContentText(getString(R.string.hosting_notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        ConnectionOwner.get(this).setHostingKeepAlive(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "kryptopass-hosting"
        private const val NOTIFICATION_ID = 7301
        private const val PREFERENCES = "kryptopass-hosting"
        private const val KEY_ENABLED = "keep_alive"

        fun isEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

        /** Saves the choice and applies it. */
        fun setEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
            applyChoice(context)
        }

        /** Only callable with the app in the foreground, which is what Android requires. */
        fun applyChoice(context: Context) {
            val intent = Intent(context, HostingService::class.java)
            if (isEnabled(context)) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.stopService(intent)
            }
        }
    }
}
