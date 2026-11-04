package com.lumvane.android.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdateCheckerTest {
    @Test
    fun comparesNumericVersions() {
        assertTrue(UpdateChecker.isNewerVersion("v1.0.2", "1.0.1"))
        assertTrue(UpdateChecker.isNewerVersion("1.10.0", "1.9.9"))
        assertTrue(UpdateChecker.isNewerVersion("2.0", "1.99.99"))
        assertFalse(UpdateChecker.isNewerVersion("1.0.1", "1.0.1"))
        assertFalse(UpdateChecker.isNewerVersion("1.0.0", "1.0.1"))
        assertFalse(UpdateChecker.isNewerVersion("invalid", "1.0.1"))
    }

    @Test
    fun parsesReleaseTag() {
        assertEquals("v1.2.3", UpdateChecker.parseLatestVersion("""{"tag_name":"v1.2.3"}"""))
        assertNull(UpdateChecker.parseLatestVersion("""{"name":"Lumvane"}"""))
        assertNull(UpdateChecker.parseLatestVersion("not json"))
    }
}
