package org.kryptopass.android.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalNetworkPermissionTest {
    @Test
    fun onlyAndroid17AndLaterEnforceAPermission() {
        assertNull(LocalNetworkPermission.required(30))
        assertNull(LocalNetworkPermission.required(36))
        assertEquals("android.permission.ACCESS_LOCAL_NETWORK", LocalNetworkPermission.required(37))
        assertEquals("android.permission.ACCESS_LOCAL_NETWORK", LocalNetworkPermission.required(38))
    }
}
