package com.smart.proxy

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class AuthRateLimiterTest {
    private val ip = "192.168.1.50"
    private val t0 = 1_000_000L

    @Before fun setUp() = AuthRateLimiter.reset()

    @Test fun notBlockedInitially() {
        assertFalse(AuthRateLimiter.isBlocked(ip, t0))
    }

    @Test fun blockedAfterFiveFailures() {
        repeat(4) { assertFalse(AuthRateLimiter.recordFailure(ip, t0)) }
        assertFalse(AuthRateLimiter.isBlocked(ip, t0))
        assertTrue(AuthRateLimiter.recordFailure(ip, t0))
        assertTrue(AuthRateLimiter.isBlocked(ip, t0))
    }

    @Test fun blockLastsSixtySeconds() {
        repeat(5) { AuthRateLimiter.recordFailure(ip, t0) }
        assertTrue(AuthRateLimiter.isBlocked(ip, t0 + 59_999))
        assertFalse(AuthRateLimiter.isBlocked(ip, t0 + 60_000))
    }

    @Test fun attemptsDuringBlockDoNotExtendIt() {
        repeat(5) { AuthRateLimiter.recordFailure(ip, t0) }
        assertTrue(AuthRateLimiter.recordFailure(ip, t0 + 50_000))
        assertFalse(AuthRateLimiter.isBlocked(ip, t0 + 60_000))
    }

    @Test fun successClearsCounter() {
        repeat(4) { AuthRateLimiter.recordFailure(ip, t0) }
        AuthRateLimiter.recordSuccess(ip)
        repeat(4) { assertFalse(AuthRateLimiter.recordFailure(ip, t0)) }
        assertFalse(AuthRateLimiter.isBlocked(ip, t0))
    }

    @Test fun failuresArePerIp() {
        repeat(5) { AuthRateLimiter.recordFailure(ip, t0) }
        assertTrue(AuthRateLimiter.isBlocked(ip, t0))
        assertFalse(AuthRateLimiter.isBlocked("192.168.1.51", t0))
    }

    @Test fun freshCounterAfterBlockExpires() {
        repeat(5) { AuthRateLimiter.recordFailure(ip, t0) }
        val t1 = t0 + 60_000
        repeat(4) { assertFalse(AuthRateLimiter.recordFailure(ip, t1)) }
        assertFalse(AuthRateLimiter.isBlocked(ip, t1))
    }
}
