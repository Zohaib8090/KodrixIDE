package com.kodrix.zohaib.service

/**
 * Decides when the background service may be started and stopped.
 *
 * After startForegroundService(), Android kills the app with
 * ForegroundServiceDidNotStartInTimeException if the service is stopped before it has
 * called startForeground(). So a stop that arrives while a start is still pending is
 * only remembered here, and the service stops itself once it is in the foreground.
 */
internal class ForegroundStartGate {
    enum class Start { FOREGROUND, PLAIN, NONE }

    private var wanted = false
    private var pending = false
    private var foreground = false

    /** How to start the service now. */
    @Synchronized
    fun requestStart(): Start {
        wanted = true
        return when {
            pending -> Start.NONE
            foreground -> Start.PLAIN
            else -> { pending = true; Start.FOREGROUND }
        }
    }

    /** True if the service can be stopped right away. */
    @Synchronized
    fun requestStop(): Boolean {
        wanted = false
        if (pending) return false
        foreground = false
        return true
    }

    /** The system refused the start, so nothing is pending. */
    @Synchronized
    fun onStartFailed() {
        pending = false
    }

    /** startForeground() was called. True if the service should keep running. */
    @Synchronized
    fun onForeground(): Boolean {
        pending = false
        foreground = wanted
        return wanted
    }

    @Synchronized
    fun onDestroyed() {
        foreground = false
    }
}
