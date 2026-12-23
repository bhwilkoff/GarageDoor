package org.humanshaped.garageagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every way the door could be tapped when nobody wants it to be, against a pretend myQ screen. */
class CommandRunnerTest {
    /** A pretend myQ screen on a pretend clock: time passes only when the runner waits. */
    private class Ui : DoorUi {
        var time = 1_000_000L
        var openTakes = 0L
        var cards = listOf(door(status = "Closed", look = "closed"))
        var covered = false
        var popupsClosed = 0
        var taps = 0
        var onTap: () -> Unit = {}
        var onTick: () -> Unit = {}
        private fun screen() = if (covered) Screen(emptyList(), null, listOf("Rate us")) else Screen(cards, Box(0, 0), emptyList())
        override fun open(stop: () -> Boolean): Pair<Screen?, String?> { time += openTakes; return screen() to null }
        override fun read() = screen()
        override fun waitHome(ms: Long, stop: () -> Boolean): Screen? { time += ms; return screen() }
        override fun closePopup(): Boolean { if (!covered) return false; covered = false; popupsClosed++; return true }
        override fun tap(at: Box): Boolean { taps++; onTap(); return true }
        override fun now() = time
        override fun sleep(ms: Long) { time += ms; onTick() }
    }

    private class Sink : DoorSink {
        val obstructions = mutableListOf<Boolean>()
        val lines = mutableListOf<String>()
        val targets = mutableListOf<DoorPhase>()
        override fun report(screen: Screen?, fault: String?) {}
        override fun fault(fault: String, slot: Int) {}
        override fun log(msg: String) { lines.add(msg) }
        override fun target(slot: Int, desired: DoorPhase) { targets.add(desired) }
        override fun obstruction(slot: Int, on: Boolean) { obstructions.add(on) }
    }

    private val ui = Ui()
    private val sink = Sink()
    private val board = CommandBoard { ui.time }
    private val runner = CommandRunner(ui, sink, board)

    private fun run(cmd: Command, name: String? = null) {
        runner.run(cmd, name)
        board.finish(cmd)
    }

    /** myQ animates the button at once and changes the status line later, as the real app does. */
    private fun movesLikeMyq(to: String, after: Long = 12_000L) {
        var tappedAt = 0L
        ui.onTap = { tappedAt = ui.time; ui.cards = listOf(ui.cards[0].copy(look = "arrow")) }
        ui.onTick = {
            if (tappedAt > 0 && ui.time - tappedAt >= after) {
                ui.cards = listOf(door(status = to, look = to.lowercase()))
                tappedAt = 0L
            }
        }
    }

    @Test fun aPlainOpenTapsOnceAndIsAccepted() {
        movesLikeMyq("Open")
        val cmd = board.submit(0, DoorPhase.OPEN).first
        run(cmd)
        assertEquals(1, ui.taps)
        assertTrue(cmd.accepted)
        assertEquals(listOf(DoorPhase.OPEN), sink.targets)
    }

    @Test fun aCommandThatReachesTheDoorTooLateDoesNotTap() {
        ui.openTakes = 60_000L
        val cmd = board.submit(0, DoorPhase.OPEN).first
        run(cmd)
        assertEquals(0, ui.taps)
        assertFalse(cmd.accepted)
    }

    @Test fun aCommandHomeGaveUpOnDoesNotTap() {
        val cmd = board.submit(0, DoorPhase.OPEN).first
        cmd.abandon()
        run(cmd)
        assertEquals(0, ui.taps)
    }

    @Test fun aReplacedCommandDoesNotTap() {
        val open = board.submit(0, DoorPhase.OPEN).first
        board.submit(0, DoorPhase.CLOSED)
        run(open)
        assertEquals(0, ui.taps)
        assertTrue(open.failed)
    }

    @Test fun aCommandReplacedJustAfterItsTapLeavesHomesTargetAlone() {
        movesLikeMyq("Open")
        val move = ui.onTap
        ui.onTap = { move(); board.submit(0, DoorPhase.CLOSED) }
        run(board.submit(0, DoorPhase.OPEN).first)
        assertEquals(1, ui.taps)
        assertEquals("Home shows the close the person asked for last", emptyList<DoorPhase>(), sink.targets)
    }

    @Test fun aPopupAfterTheTapNeverCausesASecondTap() {
        movesLikeMyq("Open")
        val move = ui.onTap
        ui.onTap = { move(); ui.covered = true }
        run(board.submit(0, DoorPhase.OPEN).first)
        assertEquals(1, ui.taps)
        assertEquals(1, ui.popupsClosed)
    }

    @Test fun aTapAPopupSwallowedIsReportedAsFailedNotRepeated() {
        ui.onTap = { ui.covered = true }
        val cmd = board.submit(0, DoorPhase.OPEN).first
        run(cmd)
        assertEquals(1, ui.taps)
        assertFalse(cmd.accepted)
    }

    @Test fun twoDoorsThatShareANameAtTapTimeAreNotPressed() {
        ui.cards = listOf(door("Side", "Closed"), door("Side", "Closed"))
        run(board.submit(0, DoorPhase.OPEN).first, "Side")
        assertEquals(0, ui.taps)
    }

    @Test fun closeWhileOpeningWaitsForTheDoorInsteadOfCallingItClosed() {
        movesLikeMyq("Open")
        val open = board.submit(0, DoorPhase.OPEN).first
        var close: Command? = null
        val tick = ui.onTick
        // The person changes their mind two seconds into the opening, while myQ still says "Closed".
        ui.onTick = { tick(); if (open.accepted && close == null) close = board.submit(0, DoorPhase.CLOSED).first }
        run(open)
        assertEquals("the earlier command steps aside", 1, ui.taps)
        assertTrue(ui.cards[0].status == "Closed")
        ui.onTick = tick
        movesLaterToOpenThenClose()
        run(close!!)
        assertEquals(2, ui.taps)
        assertTrue("it tapped only once the door had opened", statusAtSecondTap == "Open")
    }

    private var statusAtSecondTap: String? = null

    private fun movesLaterToOpenThenClose() {
        val opened = ui.time + 10_000L
        ui.onTick = { if (statusAtSecondTap == null && ui.time >= opened) ui.cards = listOf(door(status = "Open", look = "open")) }
        ui.onTap = {
            statusAtSecondTap = ui.cards[0].status
            ui.cards = listOf(ui.cards[0].copy(status = "Closing", look = "arrow"))
        }
    }

    @Test fun anAnimatedButtonAloneIsNotAnObstruction() {
        ui.cards = listOf(door(status = "Open", look = "open"))
        ui.onTap = { ui.cards = listOf(door(status = "Open", look = "arrow")) }
        run(board.submit(0, DoorPhase.CLOSED).first)
        assertEquals(emptyList<Boolean>(), sink.obstructions)
    }

    @Test fun aCloseMyqCalledClosingThatEndsOpenIsAnObstruction() {
        ui.cards = listOf(door(status = "Open", look = "open"))
        var ticks = 0
        ui.onTap = { ui.cards = listOf(door(status = "Closing", look = "arrow")) }
        ui.onTick = { if (ui.taps == 1 && ++ticks == 10) ui.cards = listOf(door(status = "Open", look = "open")) }
        run(board.submit(0, DoorPhase.CLOSED).first)
        assertEquals(listOf(true), sink.obstructions)
    }

    @Test fun aCloseForOneDoorIsNotMistakenForARepeatOfAnotherDoorsClose() {
        board.submit(0, DoorPhase.OPEN)
        board.submit(1, DoorPhase.CLOSED)
        assertTrue("door 0 gets its own close", board.submit(0, DoorPhase.CLOSED).second)
        assertFalse("the same request again is a repeat", board.submit(0, DoorPhase.CLOSED).second)
    }

    private companion object {
        fun door(name: String? = "Garage", status: String, look: String = "closed") = Card(name, status, Box(10, 10), look)
    }
}
