package com.prismcam.app.engine

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Thread-safe in-memory ring buffer storing the last 100 DroidCam handshake, socket,
 * MediaCodec, and Camera2 wire diagnostic events for live inspection in Settings -> Diagnostics.
 */
object WireDiagnostics {
    private const val MAX_ENTRIES = 100
    private const val TAG = "PrismCamWire"

    private val lock = Any()
    private val entries = ArrayDeque<String>(MAX_ENTRIES)
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _hardwareReport = MutableStateFlow("Probing Camera2 hardware capabilities...")
    val hardwareReport: StateFlow<String> = _hardwareReport.asStateFlow()

    private val _activeEncoderInfo = MutableStateFlow("Idle (no encoder active)")
    val activeEncoderInfo: StateFlow<String> = _activeEncoderInfo.asStateFlow()

    fun log(category: String, message: String) {
        val line = synchronized(lock) {
            val ts = timeFormat.format(Date())
            val formatted = "[$ts] [$category] $message"
            if (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(formatted)
            _logs.value = entries.toList()
            formatted
        }
        Log.i(TAG, line)
    }

    fun setHardwareReport(report: String) {
        _hardwareReport.value = report
    }

    fun setActiveEncoderInfo(info: String) {
        _activeEncoderInfo.value = info
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            _logs.value = emptyList()
        }
    }

    fun dumpText(): String = buildString {
        appendLine("=== PrismCam v4.2 Wire Diagnostics ===")
        appendLine(_hardwareReport.value)
        appendLine("Encoder: ${_activeEncoderInfo.value}")
        appendLine("--- Last ${entries.size} Events ---")
        synchronized(lock) {
            for (e in entries) {
                appendLine(e)
            }
        }
    }
}
