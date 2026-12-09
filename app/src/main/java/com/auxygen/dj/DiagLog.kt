package com.auxygen.dj

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** App-wide event log for connection/power/stream events (not the MIDI firehose). */
object DiagLog {
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val _events = MutableStateFlow<List<String>>(emptyList())
    val events: StateFlow<List<String>> = _events
    val startElapsed: Long = SystemClock.elapsedRealtime()

    fun log(msg: String) {
        val line = "${fmt.format(Date())}  $msg"
        android.util.Log.i("AuxDiag", msg)
        _events.update { (it + line).takeLast(500) }
    }
}
