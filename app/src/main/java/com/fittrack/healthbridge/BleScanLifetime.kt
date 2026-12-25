package com.fittrack.healthbridge

/** Main-thread scan state. Destruction permanently invalidates queued results and saves. */
internal class BleScanLifetime {
    var active: Boolean = false
        private set
    private var destroyed = false

    fun start(): Boolean {
        if (destroyed || active) return false
        active = true
        return true
    }

    /** Returns whether a platform scan needs to be stopped. */
    fun stop(): Boolean {
        val wasActive = active
        active = false
        return wasActive
    }

    fun destroy(): Boolean {
        destroyed = true
        return stop()
    }

    fun acceptsCallback(activityFinishing: Boolean, activityDestroyed: Boolean): Boolean =
        active && !destroyed && !activityFinishing && !activityDestroyed
}
