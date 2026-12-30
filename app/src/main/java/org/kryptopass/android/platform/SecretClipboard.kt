package org.kryptopass.android.platform

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Log
import java.util.UUID

/** What is copied from the vault: hidden in the preview of Android, and cleared after a while. */
object SecretClipboard {
    private const val TAG = "KryptoPassClipboard"
    private const val TOKEN = "org.kryptopass.clipboard.token"
    private const val JOB = 0x4B50
    private val handler = Handler(Looper.getMainLooper())

    /** @param clear seconds until it is cleared; null, never. */
    fun copy(context: Context, text: String, clear: Int?) {
        val app = context.applicationContext
        val token = UUID.randomUUID().toString()
        val clip = ClipData.newPlainText("KryptoPass", text)
        clip.description.extras = PersistableBundle().apply {
            // The same name before Android 13, where only some keyboards look at it.
            putBoolean("android.content.extra.IS_SENSITIVE", true)
            putString(TOKEN, token)
        }
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        forget(app)
        if (clear == null) return
        handler.postDelayed({ clear(app, token) }, handler, clear * 1000L)
        // Android stops the clock of an app that is not seen, and may end it. This wakes it up.
        val wake = JobInfo.Builder(JOB, ComponentName(app, ClipboardJob::class.java)).setMinimumLatency(clear * 1000L)
            .setExtras(PersistableBundle().apply { putString(TOKEN, token) })
        app.getSystemService(JobScheduler::class.java).schedule(wake.build())
    }

    private fun forget(app: Context) {
        handler.removeCallbacksAndMessages(handler)
        app.getSystemService(JobScheduler::class.java).cancel(JOB)
    }

    /**
     * Not if something else was copied since. That can only be known with the app in front: Android does not let it look
     * from behind. There it is cleared anyway, since a password left there is worse than a copy lost.
     */
    internal fun clear(app: Context, token: String) {
        forget(app)
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        val seen = Windows.front.value?.hasWindowFocus() == true
        val now = runCatching { clipboard.primaryClipDescription }.getOrNull()
        val other = if (now == null) seen else now.extras?.getString(TOKEN) != token
        if (!other) clipboard.clearPrimaryClip()
        Log.i(TAG, "Clipboard time over cleared=${!other} in_front=$seen")
    }

    internal fun clear(app: Context, job: JobParameters) { job.extras.getString(TOKEN)?.let { clear(app, it) } }
}

class ClipboardJob : JobService() {
    override fun onStartJob(job: JobParameters): Boolean {
        SecretClipboard.clear(applicationContext, job)
        return false
    }

    override fun onStopJob(job: JobParameters) = false
}
