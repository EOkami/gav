package com.example.simpleyolo

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tampon de logs thread-safe partagé dans toute l'application.
 * Assigner [listener] depuis le thread UI pour recevoir les mises à jour ; il est appelé depuis n'importe quel thread.
 */
object DiagLogger {

    private const val MAX_LINES = 30
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val buffer = ArrayDeque<String>()

    var listener: ((String) -> Unit)? = null

    fun log(tag: String, msg: String) {
        val line = "[${fmt.format(Date())}] $tag $msg"
        Log.d("Diag", line)
        synchronized(buffer) {
            buffer.addLast(line)
            if (buffer.size > MAX_LINES) buffer.removeFirst()
            listener?.invoke(buffer.joinToString("\n"))
        }
    }

    fun get(): String = synchronized(buffer) { buffer.joinToString("\n") }

    fun clear() = synchronized(buffer) { buffer.clear() }
}
