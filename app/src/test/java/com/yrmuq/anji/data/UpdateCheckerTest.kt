package com.yrmuq.anji.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun normalizesDevSuffixAndComparesSemVerCorrectly() {
        assertEquals("0.0.0-dev.11", UpdateChecker.normalizeVersion("0.0.0-dev.11-dev"))
        assertEquals("1.2.3", UpdateChecker.normalizeVersion("v1.2.3"))

        assertTrue(UpdateChecker.isRemoteNewer("0.0.0-dev.11", "0.0.0-dev.12"))
        assertTrue(UpdateChecker.isRemoteNewer("0.0.0-dev.11", "0.0.0"))
        assertTrue(UpdateChecker.isRemoteNewer("0.0.0-dev.11", "v0.1.0"))
        assertTrue(UpdateChecker.isRemoteNewer("1.2.0", "1.2.1"))

        assertFalse(UpdateChecker.isRemoteNewer("0.0.0-dev.11", "0.0.0-dev.11"))
        assertFalse(UpdateChecker.isRemoteNewer("0.0.0-dev.11", "0.0.0-dev.9"))
        assertFalse(UpdateChecker.isRemoteNewer("1.2.0", "1.2.0-dev.5"))
        assertFalse(UpdateChecker.isRemoteNewer("1.2.0", "1.1.9"))
    }
}
