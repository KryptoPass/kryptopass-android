package org.kryptopass.android.approval

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.kryptopass.android.R
import org.kryptopass.protocol.v1.ApprovalRequest

/** Values of `ApprovalRequest.kind` and `ApprovalResponse.decision` (Desktop docs/aprobacion-desde-telefono.md §3). */
object ApprovalWire {
    const val VERSION = 1
    const val KIND_CONFIRM = 1
    const val KIND_PASSPHRASE = 2
    const val DECISION_APPROVED = 1
    const val DECISION_DENIED = 2
    const val DECISION_PASSPHRASE = 3
    const val DECISION_UNAVAILABLE = 4
    const val MAX_OPEN_PER_SESSION = 4
    const val MAX_PASSPHRASE_BYTES = 1024
}

/** What the phone shows of one open request. Holds no secret. */
data class ApprovalView(
    val idHex: String,
    val kind: Int,
    val keyInfo: String,
    val description: String,
    val requester: String,
    /** host_name, or the local name of the paired device when the request carries none. */
    val computerName: String,
    /** Lowercase hex of the authenticated peer that asked. */
    val deviceIdHex: String,
    val expiresAtElapsed: Long,
)

/**
 * One answer waiting for the session thread. The passphrase is a private copy the session wipes
 * after encoding it, or [ApprovalLink.close] wipes if it is never sent.
 */
class PendingApprovalResponse internal constructor(
    val requestId: ByteArray,
    val decision: Int,
    val passphrase: ByteArray?,
) {
    fun wipe() {
        requestId.fill(0)
        passphrase?.fill(0)
    }

    override fun toString(): String = "PendingApprovalResponse(decision=$decision, passphrase=[redacted])"
}

/**
 * The link between one authenticated Noise session and the approvals it opened. The session
 * thread owns sending: it drains [pollOutbound] on the same session. Closing the link drops
 * every open request of that session and its notification.
 */
class ApprovalLink internal constructor(val deviceIdHex: String, internal val serial: Long) {
    private val outbound = ConcurrentLinkedQueue<PendingApprovalResponse>()
    @Volatile
    internal var closed = false
        private set

    val hasPendingOutput: Boolean get() = outbound.isNotEmpty()

    /** True while this session has a request open, so its loop answers without delay. */
    val hasOpenRequests: Boolean get() = ApprovalCenter.openCount(this) > 0

    fun pollOutbound(): PendingApprovalResponse? = outbound.poll()

    internal fun enqueue(response: PendingApprovalResponse): Boolean {
        if (closed) {
            response.wipe()
            return false
        }
        outbound.add(response)
        return true
    }

    internal fun markClosed() {
        closed = true
        while (true) outbound.poll()?.wipe() ?: break
    }
}

/**
 * Open approval requests of all sessions. The session layer feeds it, the notification and the
 * approval screen read it, and every answer goes back through the session that asked. Nothing
 * here touches the vault: it works with the vault locked.
 */
object ApprovalCenter {
    private const val TAG = "KryptoPassApproval"
    const val CHANNEL_ID = "kryptopass-approvals"
    private const val NOTIFICATION_BASE = 7400

    private class Entry(
        val view: ApprovalView,
        val requestId: ByteArray,
        val link: ApprovalLink,
        val notificationId: Int,
        val expiry: Runnable,
    )

    private val lock = Any()
    private val open = LinkedHashMap<String, Entry>()
    private var nextSerial = 1L
    private var nextNotification = 0
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _requests = MutableStateFlow<List<ApprovalView>>(emptyList())
    val requests: StateFlow<List<ApprovalView>> = _requests.asStateFlow()

    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var resumedActivities = 0

    /** Called once from the Application: knows the context and whether a screen of the app is visible. */
    fun install(application: Application) {
        if (appContext != null) return
        appContext = application.applicationContext
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { resumedActivities++ }
            override fun onActivityPaused(activity: Activity) { resumedActivities = (resumedActivities - 1).coerceAtLeast(0) }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        createChannel(application)
    }

    fun openLink(deviceIdHex: String): ApprovalLink = synchronized(lock) {
        ApprovalLink(deviceIdHex.lowercase(), nextSerial++).also {
            Log.i(TAG, "Approval: session link opened serial=${it.serial}")
        }
    }

    /** The session ended: every open request is gone, its notification too. Never answers late. */
    fun closeLink(link: ApprovalLink, reason: String) {
        val dropped = synchronized(lock) {
            link.markClosed()
            val ids = open.filterValues { it.link === link }.keys.toList()
            ids.mapNotNull { open.remove(it) }.also { publishLocked() }
        }
        dropped.forEach(::release)
        Log.i(TAG, "Approval: session link closed serial=${link.serial} dropped=${dropped.size} reason=$reason")
    }

    internal fun openCount(link: ApprovalLink): Int = synchronized(lock) { open.values.count { it.link === link } }

    /** Outcome of an incoming request, for the session log. */
    enum class Accepted { SHOWN, FULL, DUPLICATE, CLOSED }

    /** A codec-validated request from the authenticated peer of [link]. */
    fun onRequest(link: ApprovalLink, request: ApprovalRequest): Accepted {
        val maybeContext = appContext
        val requestId = request.request_id.toByteArray()
        val idHex = requestId.toHex()
        val logId = idHex.take(8)
        val entry: Entry
        val context: Context
        synchronized(lock) {
            if (link.closed) {
                requestId.fill(0)
                return Accepted.CLOSED
            }
            if (open.containsKey(idHex)) {
                Log.w(TAG, "Approval: duplicate request ignored id=$logId")
                requestId.fill(0)
                return Accepted.DUPLICATE
            }
            if (open.values.count { it.link === link } >= ApprovalWire.MAX_OPEN_PER_SESSION || maybeContext == null) {
                Log.w(TAG, "Approval: request answered unavailable id=$logId reason=${if (maybeContext == null) "no_context" else "too_many_open"}")
                link.enqueue(PendingApprovalResponse(requestId, ApprovalWire.DECISION_UNAVAILABLE, null))
                return Accepted.FULL
            }
            context = maybeContext
            val view = ApprovalView(
                idHex = idHex,
                kind = request.kind,
                keyInfo = request.key_info,
                description = request.description,
                requester = request.requester,
                computerName = request.host_name.trim().ifEmpty { pairedName(context, link.deviceIdHex) },
                deviceIdHex = link.deviceIdHex,
                expiresAtElapsed = SystemClock.elapsedRealtime() + request.expires_in_millis,
            )
            val expiry = Runnable { expire(idHex) }
            entry = Entry(view, requestId, link, NOTIFICATION_BASE + (nextNotification++ % 64), expiry)
            open[idHex] = entry
            publishLocked()
            mainHandler.postDelayed(expiry, request.expires_in_millis.toLong())
        }
        Log.i(
            TAG,
            "Approval: request shown id=$logId kind=${request.kind} expires_ms=${request.expires_in_millis} " +
                "key_info_chars=${request.key_info.length} description_chars=${request.description.length}",
        )
        mainHandler.post { notify(context, entry) }
        return Accepted.SHOWN
    }

    /** Either side withdrew it. An unknown id may have expired already: ignored. */
    fun onCancel(link: ApprovalLink, requestId: ByteArray) {
        val idHex = requestId.toHex()
        val entry = synchronized(lock) {
            val found = open[idHex]?.takeIf { it.link === link }
            if (found != null) {
                open.remove(idHex)
                publishLocked()
            }
            found
        }
        if (entry == null) {
            Log.i(TAG, "Approval: cancel for unknown request ignored id=${idHex.take(8)}")
            return
        }
        release(entry)
        Log.i(TAG, "Approval: request cancelled by peer id=${idHex.take(8)}")
    }

    fun view(idHex: String): ApprovalView? = synchronized(lock) { open[idHex]?.view }

    /**
     * Answers an open request once, through its own session. [passphrase] is copied; the caller
     * wipes its own buffer. Returns false when the request is gone (expired, cancelled, session
     * closed) or the decision does not fit its kind; nothing is sent then.
     */
    fun respond(idHex: String, decision: Int, passphrase: ByteArray? = null): Boolean {
        val logId = idHex.take(8)
        val entry = synchronized(lock) {
            val found = open[idHex] ?: run {
                Log.w(TAG, "Approval: answer dropped id=$logId reason=not_open")
                return false
            }
            if (SystemClock.elapsedRealtime() >= found.view.expiresAtElapsed) {
                Log.w(TAG, "Approval: answer dropped id=$logId reason=expired")
                return false
            }
            val fits = when (decision) {
                ApprovalWire.DECISION_APPROVED -> found.view.kind == ApprovalWire.KIND_CONFIRM && passphrase == null
                ApprovalWire.DECISION_PASSPHRASE -> found.view.kind == ApprovalWire.KIND_PASSPHRASE &&
                    passphrase != null && passphrase.size in 1..ApprovalWire.MAX_PASSPHRASE_BYTES
                ApprovalWire.DECISION_DENIED, ApprovalWire.DECISION_UNAVAILABLE -> passphrase == null
                else -> false
            }
            if (!fits) {
                Log.w(TAG, "Approval: answer dropped id=$logId reason=decision_mismatch decision=$decision kind=${found.view.kind}")
                return false
            }
            val queued = found.link.enqueue(
                PendingApprovalResponse(found.requestId.copyOf(), decision, passphrase?.copyOf()),
            )
            if (!queued) {
                Log.w(TAG, "Approval: answer dropped id=$logId reason=session_closed")
                return false
            }
            open.remove(idHex)
            publishLocked()
            found
        }
        release(entry)
        Log.i(TAG, "Approval: answer queued id=$logId decision=$decision")
        return true
    }

    private fun expire(idHex: String) {
        val entry = synchronized(lock) {
            open.remove(idHex)?.also { publishLocked() }
        } ?: return
        release(entry)
        Log.i(TAG, "Approval: request expired unanswered id=${idHex.take(8)}")
    }

    private fun release(entry: Entry) {
        mainHandler.removeCallbacks(entry.expiry)
        entry.requestId.fill(0)
        val context = appContext ?: return
        mainHandler.post {
            runCatching { context.getSystemService(NotificationManager::class.java).cancel(entry.notificationId) }
        }
    }

    private fun publishLocked() {
        _requests.value = open.values.map { it.view }
    }

    private fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.approval_channel_name), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.approval_channel_description)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            },
        )
    }

    private fun notify(context: Context, entry: Entry) {
        if (view(entry.view.idHex) == null) return
        val view = entry.view
        val remaining = (view.expiresAtElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
        val open = PendingIntent.getActivity(
            context,
            entry.notificationId,
            ApprovalActivity.intent(context, view.idHex, fromNotification = true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = if (view.kind == ApprovalWire.KIND_PASSPHRASE) {
            "${view.computerName} pide una contraseña"
        } else {
            "${view.computerName} pide tu aprobación"
        }
        val details = buildString {
            if (view.requester.isNotBlank()) append("Solicitado por ").append(view.requester).append('\n')
            if (view.keyInfo.isNotBlank()) append("Clave ").append(shortKeyInfo(view.keyInfo)).append('\n')
            append(view.description.ifBlank { "Sin descripción" })
        }
        val publicVersion = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Aprobación pendiente")
            .setContentText("Desbloquea el teléfono para verla")
            .build()
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(view.requester.ifBlank { view.description }.take(120))
            .setStyle(Notification.BigTextStyle().bigText(details))
            .setContentIntent(open)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setTimeoutAfter(remaining)
            .build()
        try {
            context.getSystemService(NotificationManager::class.java).notify(entry.notificationId, notification)
            Log.i(TAG, "Approval: notification posted id=${view.idHex.take(8)}")
        } catch (failure: SecurityException) {
            Log.w(TAG, "Approval: notification refused reason=${failure.javaClass.simpleName}")
        }
        // With a screen of the app in front the request opens right away; Android allows it then.
        if (resumedActivities > 0) {
            try {
                context.startActivity(ApprovalActivity.intent(context, view.idHex).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Log.i(TAG, "Approval: screen opened over the app id=${view.idHex.take(8)}")
            } catch (failure: RuntimeException) {
                Log.w(TAG, "Approval: screen could not open reason=${failure.javaClass.simpleName}")
            }
        }
    }

    /** Name the person gave this device, its own name, or the default one the device list shows. */
    fun pairedName(context: Context, deviceIdHex: String): String {
        val upper = deviceIdHex.uppercase()
        val alias = runCatching {
            context.getSharedPreferences("kp_device_aliases", Context.MODE_PRIVATE).getString(upper, null)
        }.getOrNull()?.takeIf { it.isNotBlank() }
        return alias ?: org.kryptopass.android.pairing.PeerNames.get(upper) ?: ("Dispositivo " + upper.take(12))
    }

    /** "n/0123…CDEF" style: enough to recognize the key without filling the notification. */
    fun shortKeyInfo(keyInfo: String): String =
        if (keyInfo.length <= 20) keyInfo else keyInfo.take(10) + "…" + keyInfo.takeLast(8)

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
