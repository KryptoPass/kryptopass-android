package org.kryptopass.android.pairing

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.android.R

/** Guards the debug APK component wiring that previously failed with ClassNotFoundException. */
@RunWith(AndroidJUnit4::class)
class PairingDiagnosticsActivityLaunchTest {
    @Test
    fun debugPairingDiagnosticsActivityIsPackagedAndCanBeLaunched() {
        ActivityScenario.launch(PairingDiagnosticsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertNotNull(activity.findViewById<android.view.View>(R.id.pairing_connect))
                assertNotNull(activity.findViewById<android.view.View>(R.id.pairing_status))
            }
        }
    }
}
