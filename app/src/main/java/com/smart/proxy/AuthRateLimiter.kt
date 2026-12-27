package com.smart.proxy

/**
 * Brute-force guard for proxy authentication: after [MAX_FAILURES] failed
 * attempts from the same IP, that IP is blocked for [BLOCK_MS]. A successful
 * login clears the counter. Pure logic with an injectable clock for tests.
 */
object AuthRateLimiter {
    const val MAX_FAILURES = 5
    const val BLOCK_MS = 60_000L

    private class Entry(var failures: Int = 0, var blockedUntil: Long = 0L)

    private val entries = HashMap<String, Entry>()

    @Synchronized
    fun isBlocked(ip: String, now: Long = System.currentTimeMillis()): Boolean {
        val entry = entries[ip] ?: return false
        if (entry.blockedUntil > now) return true
        if (entry.blockedUntil != 0L) entries.remove(ip) // block expired, fresh start
        return false
    }

    /** Records a failed attempt; returns true if the IP is now blocked. */
    @Synchronized
    fun recordFailure(ip: String, now: Long = System.currentTimeMillis()): Boolean {
        if (isBlocked(ip, now)) return true // attempts during a block don't extend it
        val entry = entries.getOrPut(ip) { Entry() }
        entry.failures++
        if (entry.failures >= MAX_FAILURES) {
            entry.blockedUntil = now + BLOCK_MS
            entry.failures = 0
            return true
        }
        return false
    }

    @Synchronized
    fun recordSuccess(ip: String) {
        entries.remove(ip)
    }

    @Synchronized
    fun reset() {
        entries.clear()
    }
}
