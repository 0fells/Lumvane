package com.lumvane.android.service

import org.junit.Assert.*
import org.junit.Test

class NetworkSelectionTest {
    private fun wifi(validated: Boolean = false, captive: Boolean = false) = NetworkPreference(validated, captive, 1)
    private fun mobile(validated: Boolean = true) = NetworkPreference(validated, false, 2)

    @Test fun validatedMobileWinsOverActiveWifiWithoutInternet() {
        assertEquals("mobile", selectUnderlyingNetwork(listOf("wifi" to wifi(), "mobile" to mobile()), "wifi"))
    }
    @Test fun systemDefaultWinsAmongValidatedNetworks() {
        assertEquals("mobile", selectUnderlyingNetwork(listOf("wifi" to wifi(true), "mobile" to mobile()), "mobile"))
    }
    @Test fun restrictedNetworkRemainsUsableWithoutAndroidValidation() {
        assertEquals("wifi", selectUnderlyingNetwork(listOf("wifi" to wifi()), null))
    }
    @Test fun captiveWifiDoesNotDisplaceUnvalidatedMobile() {
        assertEquals("mobile", selectUnderlyingNetwork(listOf("wifi" to wifi(captive = true), "mobile" to mobile(false)), "wifi"))
    }
    @Test fun absentNetworkIsReported() {
        assertNull(selectUnderlyingNetwork<String>(emptyList(), null))
    }
}
