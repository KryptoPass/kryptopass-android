package org.kryptopass.android.core

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.kryptopass.core.ffi.coreVersion
import org.kryptopass.core.ffi.initLogging
import org.kryptopass.core.ffi.selfTest

/**
 * The shared Rust core (kp-ffi). Pairing and the session run there; its logs
 * (never secrets, keys or frames) go to Logcat under `KryptoPassCore`.
 */
internal object SharedCore {
    private const val TAG = "KryptoPassCore"

    /** Sends the core's logs to Logcat; debug builds also log at debug level. */
    fun start(debug: Boolean) {
        runCatching { initLogging(verbose = debug) }
            .onFailure { error -> Log.e(TAG, "Shared core logging failed: ${error.javaClass.simpleName}") }
        if (debug) checkInDebug()
    }

    private fun checkInDebug() {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            val outcome = runCatching {
                selfTest()
                coreVersion()
            }
            outcome
                .onSuccess { version -> Log.i(TAG, "Shared core $version loaded; self test passed") }
                .onFailure { error -> Log.e(TAG, "Shared core check failed: ${error.javaClass.simpleName}") }
        }
    }
}
