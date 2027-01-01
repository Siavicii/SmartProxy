package com.smart.proxy
import org.junit.Assert.*
import org.junit.Test
class UpdateCheckerTest {
    @Test fun newer() {
        assertTrue(UpdateChecker.isNewer("v2.5.2", "2.5.1"))
        assertTrue(UpdateChecker.isNewer("2.6.0", "2.5.9"))
        assertTrue(UpdateChecker.isNewer("v3.0.0", "2.9.9"))
    }
    @Test fun equalNoUpdate() {
        assertFalse(UpdateChecker.isNewer("v2.5.2", "2.5.2"))
        assertFalse(UpdateChecker.isNewer("2.5.2", "v2.5.2"))
        assertFalse(UpdateChecker.isNewer("v2.5.2 ", "2.5.2"))
    }
    @Test fun olderNoUpdate() {
        assertFalse(UpdateChecker.isNewer("v2.5.1", "2.5.2"))
        assertFalse(UpdateChecker.isNewer("v2.4.9", "2.5.0"))
    }
}
