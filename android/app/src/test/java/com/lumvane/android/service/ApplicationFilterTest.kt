package com.lumvane.android.service

import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class ApplicationFilterTest {
    @Test fun missingAppsDoNotCountAsAnAppliedFilter() {
        val missing = mutableListOf<String>()
        val count = applyApplicationFilter(listOf("com.example.removed"), { throw PackageManager.NameNotFoundException(it) }, missing::add)
        assertEquals(0, count)
        assertEquals(listOf("com.example.removed"), missing)
    }
    @Test fun existingAppsAreKeptWhenAnotherAppWasRemoved() {
        val applied = mutableListOf<String>()
        val count = applyApplicationFilter(listOf("com.example.present", "com.example.removed", "com.example.present"), {
            if (it.endsWith("removed")) throw PackageManager.NameNotFoundException(it)
            applied += it
        }, {})
        assertEquals(1, count)
        assertEquals(listOf("com.example.present"), applied)
    }
    @Test(expected = SecurityException::class) fun unexpectedPlatformFailureIsNotSuppressed() {
        applyApplicationFilter(listOf("com.example.present"), { throw SecurityException("denied") }, {})
    }
}
