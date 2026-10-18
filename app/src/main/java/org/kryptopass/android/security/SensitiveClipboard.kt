package org.kryptopass.android.security

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import java.util.UUID

object ClipboardCleanupPreferences {
    private const val PREFS = "kp_security_prefs"
    private const val KEY_SECONDS = "clipboard_cleanup_seconds"
    const val DEFAULT_SECONDS = 30
    const val NEVER = 0
    val allowedSeconds = listOf(15, 30, 60, NEVER)

    fun getSeconds(context: Context): Int {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_SECONDS, DEFAULT_SECONDS)
        return stored.takeIf { it in allowedSeconds } ?: DEFAULT_SECONDS
    }

    fun setSeconds(context: Context, seconds: Int) {
        if (seconds !in allowedSeconds) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_SECONDS, seconds)
            .apply()
    }
}

object SensitiveClipboard {
    private const val LABEL = "KryptoPass"
    private const val TOKEN_KEY = "org.kryptopass.clipboard.token"
    private const val LEGACY_SENSITIVE_KEY = "android.content.extra.IS_SENSITIVE"

    private val handler = Handler(Looper.getMainLooper())
    private var pendingClear: Runnable? = null
    private var pendingToken: String? = null

    fun copy(
        context: Context,
        text: String,
        clearAfterSeconds: Int,
        forceClearInBackground: Boolean = true,
    ) {
        pendingClear?.let(handler::removeCallbacks)
        pendingClear = null
        pendingToken = null

        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val token = UUID.randomUUID().toString()
        val clip = ClipData.newPlainText(LABEL, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            clip.description.extras = PersistableBundle().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                } else {
                    putBoolean(LEGACY_SENSITIVE_KEY, true)
                }
                putString(TOKEN_KEY, token)
            }
        }
        clipboard.setPrimaryClip(clip)

        if (clearAfterSeconds <= 0) return

        val cleanup = Runnable {
            if (pendingToken != token) return@Runnable
            val currentToken = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching {
                    clipboard.primaryClipDescription?.extras?.getString(TOKEN_KEY)
                }.getOrNull()
            } else {
                null
            }
            if (currentToken == token || (currentToken == null && forceClearInBackground)) {
                clear(clipboard)
            }
            pendingToken = null
            pendingClear = null
        }
        pendingToken = token
        pendingClear = cleanup
        handler.postDelayed(cleanup, clearAfterSeconds * 1000L)
    }

    private fun clear(clipboard: ClipboardManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            clipboard.clearPrimaryClip()
        } else {
            clipboard.setPrimaryClip(ClipData.newPlainText(LABEL, ""))
        }
    }
}
