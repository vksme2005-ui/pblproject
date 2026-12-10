package com.twinview.app.core.logging

import android.util.Log

interface Logger {
    fun d(tag: String, message: String)
    fun i(tag: String, message: String)
    fun w(tag: String, message: String, t: Throwable? = null)
    fun e(tag: String, message: String, t: Throwable? = null)
}

/**
 * Logcat logger. Debug/info lines are dropped in release builds. Never log tokens, passwords,
 * API keys, or user-entered content; [redact] is applied as a safety net.
 */
class AndroidLogger(private val verbose: Boolean) : Logger {
    override fun d(tag: String, message: String) { if (verbose) Log.d(PREFIX + tag, redact(message)) }
    override fun i(tag: String, message: String) { if (verbose) Log.i(PREFIX + tag, redact(message)) }
    override fun w(tag: String, message: String, t: Throwable?) { Log.w(PREFIX + tag, redact(message), t) }
    override fun e(tag: String, message: String, t: Throwable?) { Log.e(PREFIX + tag, redact(message), t) }

    companion object {
        private const val PREFIX = "TV/"
        private val JWT = Regex("eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}")
        private val BEARER = Regex("(?i)(bearer\\s+)[^\\s\"]+")
        fun redact(s: String) = BEARER.replace(JWT.replace(s, "<jwt>"), "$1<redacted>")
    }
}
