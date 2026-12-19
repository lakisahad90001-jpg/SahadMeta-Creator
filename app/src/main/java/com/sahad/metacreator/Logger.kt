package com.sahad.metacreator

import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

object Logger {
    interface Sink {
        fun onLog(line: String)
        fun onCleared() {}
    }

    private val sinks = CopyOnWriteArrayList<Sink>()
    private val historyBuf = mutableListOf<String>()
    private val main = Handler(Looper.getMainLooper())
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun addSink(s: Sink) { if (!sinks.contains(s)) sinks.add(s) }
    fun removeSink(s: Sink) { sinks.remove(s) }
    fun history(): List<String> = synchronized(historyBuf) { historyBuf.toList() }

    fun clear() {
        synchronized(historyBuf) { historyBuf.clear() }
        sinks.forEach { s -> main.post { s.onCleared() } }
    }

    fun log(msg: String) {
        val line = "[${fmt.format(Date())}] $msg"
        synchronized(historyBuf) {
            historyBuf.add(line)
            if (historyBuf.size > 300) historyBuf.removeAt(0)
        }
        sinks.forEach { s -> main.post { s.onLog(line) } }
    }
}
