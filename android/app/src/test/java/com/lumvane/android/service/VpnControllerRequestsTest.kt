package com.lumvane.android.service

import android.content.Context
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VpnControllerRequestsTest {
    @After fun reset() { VpnController.setState(VpnState.Stopped) }

    @Test fun stopImmediatelyAfterStartDispatchesCancellation() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("vpn_service", Context.MODE_PRIVATE).edit().clear().commit()
        File(context.filesDir, "last_vpn_start.json").writeText("{\"config\":\"{}\"}")
        VpnController.setState(VpnState.Stopped)
        assertTrue(VpnController.startLast(context))
        val start = shadowOf(context).nextStartedService
        assertEquals(LumVpnService.ACTION_START, start.action)
        assertEquals(VpnState.Starting, VpnController.state.value)
        VpnController.stop(context)
        val stop = shadowOf(context).nextStartedService
        assertNotNull("Stop must reach the service while start is pending", stop)
        assertEquals(LumVpnService.ACTION_STOP, stop.action)
        assertFalse(VpnPrefs(context).wantRunning)
        assertFalse(vpnRequests.isCurrent(start.getLongExtra(LumVpnService.EXTRA_REQUEST, 0)))
        assertTrue(vpnRequests.isCurrent(stop.getLongExtra(LumVpnService.EXTRA_REQUEST, 0)))
    }
}
