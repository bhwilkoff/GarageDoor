package org.humanshaped.garageagent

/**
 * Decides whether a check of the door is queued. A scheduled one waits [gapMs] after the last; one
 * a person asked for does not, and either joins a check that is already running.
 */
class CheckGate(private val gapMs: Long = 30_000L) {
    private var last: Long? = null
    @Volatile var pending = false
        private set

    @Synchronized
    fun request(now: Long, asked: Boolean): Boolean {
        val since = last?.let { now - it }
        // A check that never reported back must not stop every later one.
        if (pending && since != null && since < 3 * 60_000L) return false
        if (!asked && since != null && since < gapMs) return false
        last = now
        pending = true
        return true
    }

    fun done() { pending = false }
}
