package org.humanshaped.garageagent

enum class DoorPhase(val hap: Int?) {
    OPEN(0), CLOSED(1), OPENING(2), CLOSING(3), STOPPED(4), UNKNOWN(null);

    val isMoving get() = this == OPENING || this == CLOSING
}

object DoorText {
    /** Maps myQ's status line ("Closed for 23 hours", "Opening for 2 seconds") to a phase. */
    fun parse(text: String?): DoorPhase {
        val t = text?.trim()?.lowercase() ?: return DoorPhase.UNKNOWN
        return when {
            t.startsWith("opening") -> DoorPhase.OPENING
            t.startsWith("closing") -> DoorPhase.CLOSING
            t.startsWith("closed") -> DoorPhase.CLOSED
            t.startsWith("open") -> DoorPhase.OPEN
            t.startsWith("stopped") -> DoorPhase.STOPPED
            else -> DoorPhase.UNKNOWN
        }
    }
}

/** What the agent knows about the door, and when it learned it. */
data class DoorSnapshot(
    val phase: DoorPhase,
    val rawText: String?,
    val seenAt: Long,
    val fault: String? = null,
)

/**
 * A fault that could not read the door learns nothing about it: the last known words stay, with the
 * time they were learned, so "last seen closed" never claims to be newer than it is.
 */
fun keepLastKnown(old: DoorSnapshot, new: DoorSnapshot): DoorSnapshot =
    if (new.fault == null || new.phase != DoorPhase.UNKNOWN) new
    else new.copy(rawText = old.rawText, seenAt = if (old.rawText == null) new.seenAt else old.seenAt)

/** A reading older than this is no longer the door's state. */
const val STALE_MS = 30 * 60_000L

/** How long the last reading stands once nothing can read the door (no hidden display, or no accessibility service). */
const val DISPLAY_GRACE_MS = 2 * 60_000L

/** Whether the door has gone unread since [missingSince], with no reading by any other way, for too long to trust the last one. */
fun doorUnwatched(now: Long, missingSince: Long, lastReadAt: Long): Boolean =
    now - maxOf(missingSince, lastReadAt) > DISPLAY_GRACE_MS

/**
 * Why nothing is watching the door, once the last reading is too old to stand in for it; null while
 * a reading stands. Each "since" is 0 while that part is working.
 */
fun blindFault(now: Long, serviceGoneSince: Long, displayMissingSince: Long, lastReadAt: Long): String? = when {
    serviceGoneSince > 0 -> "Accessibility service is off".takeIf { doorUnwatched(now, serviceGoneSince, lastReadAt) }
    displayMissingSince > 0 -> "The private myQ screen is down".takeIf { doorUnwatched(now, displayMissingSince, lastReadAt) }
    else -> null
}

/** A reading older than this is not called the door's state on the phone's own screen. */
const val READING_FRESH_MS = 5 * 60_000L

fun agoWords(t: Long, now: Long): String {
    val minutes = (now - t) / 60_000L
    fun many(n: Long, unit: String) = "$n $unit${if (n == 1L) "" else "s"} ago"
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> many(minutes, "minute")
        minutes < 48 * 60 -> many(minutes / 60, "hour")
        else -> many(minutes / (24 * 60), "day")
    }
}

/** The door's state for the headline: "closed" only while the reading is fresh, then "last seen closed". */
fun headlineWords(s: DoorSnapshot, now: Long): String {
    val last = if (s.phase != DoorPhase.UNKNOWN) s.phase else DoorText.parse(s.rawText)
    if (last == DoorPhase.UNKNOWN || s.seenAt == 0L) return "unknown"
    val fresh = s.fault == null && s.phase != DoorPhase.UNKNOWN && now - s.seenAt <= READING_FRESH_MS
    return (if (fresh) "" else "last seen ") + last.name.lowercase()
}

/** How to say what is known about a door: its state now, or when it was last seen and as what. */
fun stateWords(s: DoorSnapshot, now: Long, ago: (Long) -> String): String {
    fun word(p: DoorPhase) = p.name.lowercase()
    if (s.fault == null && s.phase != DoorPhase.UNKNOWN && s.seenAt > 0 && now - s.seenAt <= STALE_MS) return word(s.phase)
    val last = if (s.phase != DoorPhase.UNKNOWN) s.phase else DoorText.parse(s.rawText)
    return if (last == DoorPhase.UNKNOWN || s.seenAt == 0L) "unknown" else "last seen ${word(last)}, ${ago(s.seenAt)}"
}
