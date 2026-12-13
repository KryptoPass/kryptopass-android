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
 * The shared Rust core (kp-ffi). Nothing in the app uses it yet: debug builds
 * load it once at start and check that calls and async calls reach it.
 */
internal object SharedCore {
    private const val TAG = "KryptoPassCore"

    fun checkInDebug() {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            val outcome = runCatching {
                initLogging(verbose = true)
                selfTest()
                coreVersion()
            }
            outcome
                .onSuccess { version -> Log.i(TAG, "Shared core $version loaded; self test passed") }
                .onFailure { error -> Log.e(TAG, "Shared core check failed: ${error.javaClass.simpleName}") }
        }
    }
}
