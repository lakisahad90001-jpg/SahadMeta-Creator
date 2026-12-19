package com.sahad.metacreator

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

object ResultStore {
    interface Listener { fun onResultsChanged() }

    private val lines = CopyOnWriteArrayList<String>()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val main = Handler(Looper.getMainLooper())

    fun addListener(l: Listener) { if (!listeners.contains(l)) listeners.add(l) }
    fun removeListener(l: Listener) { listeners.remove(l) }

    fun add(line: String) {
        if (!lines.contains(line)) {
            lines.add(line)
            notifyAllListeners()
        }
    }

    fun all(): List<String> = lines.toList()

    fun clear() {
        lines.clear()
        notifyAllListeners()
    }

    fun persist(ctx: Context) {
        ctx.getSharedPreferences("results", Context.MODE_PRIVATE)
            .edit().putString("dump", lines.joinToString("\n")).apply()
    }

    fun restore(ctx: Context) {
        val dump = ctx.getSharedPreferences("results", Context.MODE_PRIVATE)
            .getString("dump", "") ?: ""
        if (dump.isNotBlank()) {
            lines.clear()
            dump.lines().forEach { if (it.isNotBlank()) lines.add(it) }
            notifyAllListeners()
        }
    }

    private fun notifyAllListeners() {
        listeners.forEach { l -> main.post { l.onResultsChanged() } }
    }
}
