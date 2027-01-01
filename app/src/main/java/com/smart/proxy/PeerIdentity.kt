package com.smart.proxy

/**
 * One canonical identity for an accepted client, used identically at accept
 * time, in the HTTP/SOCKS handlers, in byte accounting and on close.
 *
 * The fd listener can hand back an empty peer address on some phones; the
 * old code then registered the device as "?" at accept time while the
 * handler accounted bytes under "unknown", leaving a permanent fake
 * "Device ? • 0 B" row. Canonicalising here (and reading the real peer via
 * Os.getpeername in FdSockets) removes that split.
 */
object PeerIdentity {
    const val UNKNOWN_PEER = "unknown"

    /** Normalise a raw peer host address; never returns "?" or blank. */
    fun canonical(raw: String?): String {
        var ip = raw?.trim().orEmpty()
        if (ip.isEmpty() || ip == "?" || ip.equals(UNKNOWN_PEER, ignoreCase = true)) {
            return UNKNOWN_PEER
        }
        // Strip IPv6 zone id (fe80::1%wlan0) and brackets.
        ip = ip.removeSurrounding("[", "]").substringBefore('%')
        // IPv4-mapped IPv6 (::ffff:192.168.1.5) is the same device as IPv4.
        if (ip.startsWith("::ffff:", ignoreCase = true)) {
            val v4 = ip.substring(7)
            if (v4.count { it == '.' } == 3) ip = v4
        }
        if (ip == "0.0.0.0" || ip == "::" || ip == "0:0:0:0:0:0:0:0") return UNKNOWN_PEER
        return ip
    }

    fun isUnknown(ip: String): Boolean = canonical(ip) == UNKNOWN_PEER

    /**
     * Deterministic listener self-test match: the probe records its own
     * source port before connecting, so the accept loop can drop exactly
     * that connection even when the peer IP comes back empty/unknown.
     * A real client never matches unless it reuses the probe's exact
     * source port inside the short probe window from a local address.
     */
    fun isSelfTestPeer(
        peerIp: String,
        peerPort: Int,
        expectedSourcePorts: Collection<Int>,
        nowMs: Long,
        probeUntilMs: Long,
        localIps: Collection<String?>
    ): Boolean {
        if (nowMs > probeUntilMs) return false
        if (peerPort <= 0 || peerPort !in expectedSourcePorts) return false
        val ip = canonical(peerIp)
        if (ip == UNKNOWN_PEER) return true
        val locals = localIps.filterNotNull().map { canonical(it) }.toSet()
        return ip == "127.0.0.1" || ip == "::1" || ip in locals
    }
}
