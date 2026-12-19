package com.smart.proxy

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque

object RequestLogTracker {

    enum class RouteType {
        DIRECT, PROXY, BLOCKED
    }

    data class LogEntry(
        val timeText: String,
        val host: String,
        val route: RouteType,
        val protocol: String,
        val clientIp: String
    )

    private val logs = ConcurrentLinkedDeque<LogEntry>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun record(host: String, route: RouteType, protocol: String, clientIp: String) {
        if (host.isBlank()) return
        val entry = LogEntry(
            timeText = timeFmt.format(Date()),
            host = host,
            route = route,
            protocol = protocol,
            clientIp = clientIp
        )
        logs.addFirst(entry)
        while (logs.size > 40) {
            logs.removeLast()
        }
    }

    fun getSnapshot(limit: Int = 20): List<LogEntry> {
        return logs.take(limit)
    }

    fun clear() {
        logs.clear()
    }
}
