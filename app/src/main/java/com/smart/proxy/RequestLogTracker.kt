package com.smart.proxy

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicLong

object RequestLogTracker {

    enum class RouteType {
        DIRECT, PROXY, HEALED, SAVED, BLOCKED
    }

    data class LogEntry(
        val timeText: String,
        val host: String,
        val route: RouteType,
        val protocol: String,
        val clientIp: String,
        val tag: String = ""
    )

    val revision = AtomicLong(0)

    private val logs = ConcurrentLinkedDeque<LogEntry>()
    private val timeFmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    }

    fun record(host: String, route: RouteType, protocol: String, clientIp: String, tag: String = "") {
        if (host.isBlank()) return
        val formattedTime = timeFmt.get()?.format(Date()) ?: ""
        val entry = LogEntry(
            timeText = formattedTime,
            host = host,
            route = route,
            protocol = protocol,
            clientIp = clientIp,
            tag = tag
        )
        logs.addFirst(entry)
        while (logs.size > 50) {
            logs.pollLast() ?: break
        }
        revision.incrementAndGet()
    }

    fun getSnapshot(limit: Int = 20): List<LogEntry> {
        return logs.take(limit)
    }

    fun clear() {
        logs.clear()
        revision.incrementAndGet()
    }
}
