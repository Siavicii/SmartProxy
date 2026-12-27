package com.smart.proxy
import org.junit.Assert.*
import org.junit.Test
class UpdateCheckerTest {
    @Test fun newer() { assertTrue(UpdateChecker.isNewer("v2.4.0", "2.3.0")); assertTrue(UpdateChecker.isNewer("2.3.1", "2.3.0")) }
    @Test fun sameOrOlder() { assertFalse(UpdateChecker.isNewer("v2.3.0", "2.3.0")); assertFalse(UpdateChecker.isNewer("v2.2.9", "2.3.0")) }
}
