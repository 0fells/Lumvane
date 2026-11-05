package com.lumvane.android.service

import org.junit.Assert.*
import org.junit.Test

class VpnRequestsTest {
    @Test fun stopInvalidatesQueuedAndRunningStart() {
        val requests = VpnRequestGeneration()
        val start = requests.next()
        val stop = requests.next()
        assertFalse(requests.isCurrent(start))
        assertTrue(requests.isCurrent(stop))
    }
    @Test fun newerStartCannotBeStoppedByOlderCommand() {
        val requests = VpnRequestGeneration()
        val stop = requests.next()
        val start = requests.next()
        requests.adopt(stop)
        assertTrue(requests.isCurrent(start))
        assertFalse(requests.isCurrent(stop))
    }
    @Test fun pendingIntentSurvivesProcessRecreation() {
        val requests = VpnRequestGeneration()
        requests.adopt(17)
        assertTrue(requests.isCurrent(17))
        assertEquals(18L, requests.next())
    }
}
