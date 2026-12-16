package com.shiru.aniyomibridge.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel {
    INFO,
    HTTP,
    WARN,
    ERROR,
}

data class BridgeLogEntry(
    val id: Long,
    val timestamp: String,
    val level: LogLevel,
    val tag: String,
    val message: String,
)

object BridgeLogger {
    private const val MAX_ENTRIES = 500
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var counter = 0L

    private val _logs = MutableStateFlow<List<BridgeLogEntry>>(emptyList())
    val logs: StateFlow<List<BridgeLogEntry>> = _logs.asStateFlow()

    fun log(level: LogLevel, tag: String, message: String) {
        val entry = synchronized(this) {
            counter += 1
            BridgeLogEntry(
                id = counter,
                timestamp = timeFormat.format(Date()),
                level = level,
                tag = tag,
                message = message,
            )
        }
        synchronized(_logs) {
            val updated = (_logs.value + entry).takeLast(MAX_ENTRIES)
            _logs.value = updated
        }
    }

    fun info(tag: String, message: String) = log(LogLevel.INFO, tag, message)
    fun http(tag: String, message: String) = log(LogLevel.HTTP, tag, message)
    fun warn(tag: String, message: String) = log(LogLevel.WARN, tag, message)
    fun error(tag: String, message: String) = log(LogLevel.ERROR, tag, message)

    fun clear() {
        synchronized(_logs) {
            _logs.value = emptyList()
        }
    }
}
