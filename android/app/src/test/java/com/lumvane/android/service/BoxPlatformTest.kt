package com.lumvane.android.service

import android.net.VpnService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [MissingPackageVpnBuilder::class])
class BoxPlatformTest {
    @Test fun allMissingAllowedAppsFailBeforeEstablishingVpn() {
        val service = Robolectric.buildService(VpnService::class.java).create().get()
        val platform = BoxPlatform(service, VpnSettings())
        val error = runCatching { platform.openTun("""{
            "mtu":1280,
            "include_package":["com.example.definitelyremoved"]
        }""") }.exceptionOrNull()
        assertTrue("The missing-app filter must stop VPN setup: $error", error is IllegalStateException)
        assertEquals(service.getString(com.lumvane.android.R.string.vpn_apps_missing), error!!.message)
    }
}

@org.robolectric.annotation.Implements(VpnService.Builder::class)
class MissingPackageVpnBuilder {
    @org.robolectric.annotation.Implementation
    fun addAllowedApplication(name: String): VpnService.Builder {
        throw android.content.pm.PackageManager.NameNotFoundException(name)
    }
}
