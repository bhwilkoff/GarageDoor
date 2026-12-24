package org.humanshaped.garageagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Share report ends up in a public issue, and the setup screen must not call an old reading current. */
class ReportTest {
    private val report = """
        Agent 1.8 · myQ 5.326
        Door 0 (Maple Street): CLOSED raw="Closed for 3 hours" seen=2 min ago
        12-23 09:00:01 HAP connection closed: 1A2B3C4D (192.168.1.20)
        12-23 09:00:02 HAP 1A2B3C4D PUT /characteristics {"value":"Grandma's door"}
        12-23 09:00:03 myQ notification: Maple Street / Opened by Sam
        12-23 09:00:04 No door on the hidden display (myQ shows [Serial Number, CG0812345])
        12-23 09:00:05 Closing a pop-up over myQ ("Hi Sam") with "Dismiss"
        12-23 09:00:06 code 314-15-926 from fe80::1c2b:3aff:fe4d:5e6f%wlan0 for sam@example.com
    """.trimIndent()

    @Test fun nothingPersonalSurvives() {
        val out = Redact.report(report, listOf("Maple Street"), "314-15-926")
        for (secret in listOf("Maple", "1A2B3C4D", "192.168", "Grandma", "Sam", "CG0812345", "314-15-926", "fe80", "@")) {
            assertFalse("$secret is still in:\n$out", out.contains(secret))
        }
        assertTrue("the door's status words stay", out.contains("raw=\"Closed for 3 hours\""))
        assertTrue("times stay", out.contains("12-23 09:00:06"))
    }

    @Test fun aNotificationWithTwoLinesStaysMasked() {
        val entry = Redact.oneLine("myQ notification: Garage / Opened\nby Sam Rivera")
        val out = Redact.report("12-23 09:00:03 $entry", emptyList(), "314-15-926")
        assertFalse(out, out.contains("Sam"))
    }

    @Test fun anUnreadableStatusDoesNotMakeAnOldReadingLookNew() {
        val hour = 60 * 60_000L
        val closed = DoorSnapshot(DoorPhase.CLOSED, "Closed", 10 * hour)
        val odd = DoorSnapshot(DoorPhase.UNKNOWN, "Updating", 12 * hour, "Unrecognized myQ status")
        val kept = keepLastKnown(closed, odd)
        assertEquals("last seen closed, 120 min ago", stateWords(kept, 12 * hour) { "${(12 * hour - it) / 60_000} min ago" })
        assertEquals("a good reading replaces it", closed, keepLastKnown(odd, closed))
    }

    @Test fun aNameTheDoorNoLongerHasIsMaskedToo() {
        val out = Redact.report("Door \"Elm Street\": OPEN\nDoor \"Maple Street\": CLOSED", listOf("Maple Street"), "314-15-926")
        assertEquals("Door \"…\": OPEN\nDoor \"door A\": CLOSED", out)
    }

    @Test fun aReadingFromTheRealScreenStandsWhileTheHiddenDisplayIsDown() {
        val down = 1_000_000L
        val later = down + DISPLAY_GRACE_MS + 1
        assertTrue("nothing has read the door since", doorUnwatched(later, down, down - 1))
        assertFalse("a command has just read it", doorUnwatched(later, down, later - 5_000))
    }

    @Test fun aLastReadingStopsStandingOnceNothingCanReadTheDoor() {
        val gone = 1_000_000L
        val later = gone + DISPLAY_GRACE_MS + 1
        assertNull("the last reading stands for a moment", blindFault(gone + 60_000L, gone, 0L, gone - 1))
        assertEquals("Accessibility service is off", blindFault(later, gone, 0L, gone - 1))
        assertEquals("The private myQ screen is down", blindFault(later, 0L, gone, gone - 1))
        assertNull("everything is working", blindFault(later, 0L, 0L, gone - 1))
    }

    @Test fun onlyStatusWordsAreKeptFromMyqsScreen() {
        assertEquals("Opening for 2 seconds", Redact.screenText("Opening for 2 seconds"))
        assertEquals("…", Redact.screenText("Open account for sam@example.com"))
    }

    @Test fun anOldReadingIsNotShownAsTheCurrentState() {
        val hour = 60 * 60_000L
        val ago = { _: Long -> "1 hour ago" }
        val closed = DoorSnapshot(DoorPhase.CLOSED, "Closed", 10 * hour)
        assertEquals("closed", stateWords(closed, 10 * hour + 1_000, ago))
        assertEquals("last seen closed, 1 hour ago", stateWords(closed, 11 * hour, ago))
        val faulted = DoorSnapshot(DoorPhase.UNKNOWN, "Closed", 10 * hour, "myQ did not show the door")
        assertEquals("last seen closed, 1 hour ago", stateWords(faulted, 10 * hour + 1_000, ago))
        assertEquals("unknown", stateWords(DoorSnapshot(DoorPhase.UNKNOWN, null, 0L, "x"), 10 * hour, ago))
    }
}
