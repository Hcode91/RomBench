package com.rombench.app.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Thread-safe live log buffer backing the collapsible Conversion / Decryption log panel.
 */
object LogStream {
    private const val MAX_LINES = 500
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun append(message: String) {
        val stamp = synchronized(timeFmt) { timeFmt.format(Date()) }
        val entry = "[$stamp] $message"
        _lines.update { current ->
            if (current.size >= MAX_LINES) current.drop(current.size - MAX_LINES + 1) + entry
            else current + entry
        }
    }

    fun clear() {
        _lines.value = emptyList()
    }
}
