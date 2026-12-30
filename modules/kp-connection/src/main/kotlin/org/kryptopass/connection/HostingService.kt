package org.kryptopass.connection

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * What the user turns on to keep accepting their linked devices with the app closed. The visible
 * notification is the point: Android and the user both know the device is listening. It never
 * admits a new device, since pairing still takes an invitation and the SAS on screen.
 */
class HostingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        nameChannel()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        try {
            startForeground(NOTIFICATION_ID, notification(), type)
        } catch (failure: RuntimeException) {
            // Android can refuse a restart from the background; the app starts it again when opened.
            android.util.Log.w("KryptoPassPairing", "Hosting service refused reason=${failure.javaClass.simpleName}")
            stopSelf()
            return
        }
        follow(Connection.get())
    }

    /** Android can also make it again by itself, when what was chosen is not known yet: until then nobody comes in. */
    private fun follow(connection: Connection) = scope.launch {
        connection.choices.changes.onStart { emit(Unit) }.map { serviceTurn(connection.choices.current()) }.distinctUntilChanged()
            .collect { turn ->
                connection.keepAlive(turn == ServiceTurn.Stay)
                if (turn == ServiceTurn.Stop) stopSelf()
            }
    }

    /** Android keeps the name with which it was made until it is made again. */
    private fun nameChannel() = getSystemService(NotificationManager::class.java).createNotificationChannel(
        NotificationChannel(CHANNEL_ID, getString(R.string.hosting_channel_name), NotificationManager.IMPORTANCE_LOW),
    )

    /** The language may have changed. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        nameChannel()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    private fun notification(): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_hosting)
            .setContentTitle(getString(R.string.hosting_notification_title))
            .setContentText(getString(R.string.hosting_notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        scope.cancel()
        Connection.get().keepAlive(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "kryptopass-hosting"
        private const val NOTIFICATION_ID = 7301
        /** Only with the app in front, which is what Android requires. */
        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, HostingService::class.java))

        fun stop(context: Context) {
            context.stopService(Intent(context, HostingService::class.java))
        }
    }
}
