package com.maxkendall.speakercast.util

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Small in-memory log of what happened during discovery and casting. It can be copied from
 * the app's menu, which makes problems on a real network diagnosable without adb.
 */
object DiagLog {
    private const val MAX_LINES = 400
    private val lines = ArrayDeque<String>()
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** Optional mirror (android.util.Log in the app, nothing in unit tests). */
    @Volatile var mirror: ((String) -> Unit)? = null

    fun log(message: String) {
        val line = synchronized(this) {
            val l = "${timeFormat.format(Date())} $message"
            if (lines.size >= MAX_LINES) lines.removeFirst()
            lines.addLast(l)
            l
        }
        mirror?.invoke(line)
    }

    fun dump(): String = synchronized(this) { lines.joinToString("\n") }

    fun clear() = synchronized(this) { lines.clear() }
}
