package org.kryptopass.android.approval

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.kryptopass.android.R
import org.kryptopass.android.autofill.AutofillActivity
import org.kryptopass.android.platform.Windows
import org.kryptopass.android.platform.textOf
import org.kryptopass.connection.R as Connected

/** Tells the person that a linked computer asks for something: a notification and, with the app in front, its page at once. */
internal class ApprovalNotices(private val context: Context, nameOf: (String) -> String?) {
    private val main = Handler(Looper.getMainLooper())
    private val notifications = context.getSystemService(NotificationManager::class.java)

    val desk = ApprovalDesk(
        SystemClock::elapsedRealtime,
        { wait, action -> val run = Runnable { action() }; main.postDelayed(run, wait); { main.removeCallbacks(run) } },
        nameOf, { request -> main.post { show(request) } }, { request -> main.post { notifications.cancel(request.id, NOTICE) } },
    )

    /** Before the first request, and again when the language changes: Android keeps the name that it was given. */
    fun nameChannel() = notifications.createNotificationChannel(NotificationChannel(CHANNEL, textOf(R.string.app_approval_channel), NotificationManager.IMPORTANCE_HIGH).apply {
        description = textOf(R.string.app_approval_channel_text)
        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
    })

    private fun show(request: Request) {
        if (!desk.isOpen(request.id)) return
        val open = PendingIntent.getActivity(
            context, request.id.hashCode(), ApprovalActivity.intent(context, request.id, chosen = true).setIdentifier(request.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun notice() = Notification.Builder(context, CHANNEL).setSmallIcon(Connected.drawable.ic_hosting)
        val details = listOfNotNull(
            request.requester.ifEmpty { null }?.let { textOf(R.string.app_approval_who, it) }, request.keyInfo.ifEmpty { null }?.let { textOf(R.string.app_approval_key, it) },
            request.description.ifEmpty { textOf(R.string.app_approval_no_reason) },
        )
        val notice = notice()
            .setContentTitle(textOf(if (request.password) R.string.app_approval_asks_password else R.string.app_approval_asks, request.computer))
            .setContentText(details.first().take(120)).setStyle(Notification.BigTextStyle().bigText(details.joinToString("\n")))
            .setContentIntent(open).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(notice().setContentTitle(textOf(R.string.app_approval_public)).setContentText(textOf(R.string.app_approval_public_text)).build())
            .setTimeoutAfter((request.until - SystemClock.elapsedRealtime()).coerceAtLeast(1)).build()
        notifications.notify(request.id, NOTICE, notice)
        // Only with the app in front: Android does not let it otherwise. Filling in another app is not to be interrupted.
        val front = Windows.front.value?.takeIf { it !is AutofillActivity } ?: return
        try { front.startActivity(ApprovalActivity.intent(context, request.id, chosen = false)) } catch (failure: RuntimeException) { Log.w(TAG, "Page not opened error=${failure.javaClass.simpleName}") }
    }

    private companion object {
        const val TAG = "KryptoPassApproval"
        const val CHANNEL = "kryptopass-approvals"
        const val NOTICE = 7400
    }
}
