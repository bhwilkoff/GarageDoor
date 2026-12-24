package org.humanshaped.garageagent

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

// Everything that decides whether the door gets tapped, with no Android in it,
// so it can be tested against a pretend screen (src/test).

/** Where to tap. */
data class Box(val x: Int, val y: Int)

/** One door on myQ's home screen: its name, status line, and button, read from the same card. */
data class Card(val name: String?, val status: String?, val button: Box?, val look: String? = null)

data class Screen(val cards: List<Card>, val homeTab: Box?, val texts: List<String>) {
    /** Any door's status: whether myQ is showing doors at all. */
    val status: String? get() = cards.firstOrNull { it.status != null }?.status
    val signature: String get() = cards.joinToString("|") { "${it.name}=${it.status}" }

    /**
     * myQ's home screen: door cards under the bottom tab bar. Other screens reuse the same view
     * ids (Opener Settings labels the serial number "device_status"), so a card alone is not a door.
     */
    val atHome: Boolean get() = homeTab != null && cards.isNotEmpty()

    /** The one card for a door by its myQ name (with no name, the only card); never a guess between two. */
    fun card(name: String?): Card? = if (name == null) cards.singleOrNull() else cards.singleOrNull { it.name == name }
}

fun duplicateNames(cards: List<Card>): Set<String> =
    cards.mapNotNull { it.name }.groupBy { it }.filter { it.value.size > 1 }.keys

/** Why the agent will not press anything on a screen with these cards, in plain words. */
fun problemWith(cards: List<Card>): String? {
    val dupes = duplicateNames(cards)
    return when {
        dupes.isNotEmpty() -> "myQ shows more than one door named \"${dupes.first()}\". Give each door its own name in myQ, and Garage Agent will tell them apart."
        cards.size > 1 && cards.any { it.name == null } -> "myQ shows ${cards.size} doors, but Garage Agent could not read all of their names, so it will not press anything."
        else -> null
    }
}

/** Which button may close something that covers myQ's home screen. */
object Popups {
    /**
     * Buttons that close a pop-up without agreeing to anything, best first. A label must match
     * whole, so "Yes, rate it now" or "No, send feedback" never match "no" or "rate".
     */
    val dismiss = listOf(
        "dismiss", "not now", "no thanks", "no, thanks", "maybe later", "remind me later", "ask me later",
        "later", "skip", "cancel", "close", "got it", "ok", "okay", "done", "continue", "wait",
    )

    /** Next to a door, only labels that can never mean "go ahead": no "ok" on a "Close the door?" question. */
    val safeNearDoor = listOf(
        "dismiss", "not now", "no thanks", "no, thanks", "maybe later", "remind me later", "ask me later", "later", "skip", "cancel",
    )
    /** Android's own button on its "app isn't responding" box: its "close" is not about a door. */
    private val systemButtons = listOf("close app")
    private val doorWords = Regex("\\b(doors?|garages?|gates?|openers?|open|opens|opened|opening|close|closes|closed|closing)\\b", RegexOption.IGNORE_CASE)

    fun label(text: String): String? = text.trim().trimEnd('.', '!').lowercase().ifEmpty { null }

    /**
     * The label to press among [labels] (the buttons on screen), or null when none is safe.
     * [texts] is everything the pop-up says; [doorNames] are the doors' names in myQ.
     */
    fun choose(labels: Collection<String>, texts: List<String>, doorNames: Collection<String>): String? {
        // A button's own label is not the question: "Close" under a what's-new card is only the way out.
        val said = texts.filter { label(it).let { l -> l !in dismiss && l !in systemButtons } }
        val names = doorNames.map { it.trim() }.filter { it.isNotEmpty() }
            .map { Regex("(?<!\\w)${Regex.escape(it)}(?!\\w)", RegexOption.IGNORE_CASE) }
        val nearDoor = said.any { text -> doorWords.containsMatchIn(text) || names.any { it.containsMatchIn(text) } }
        return (if (nearDoor) safeNearDoor else dismiss).firstOrNull { it in labels }
    }
}

/**
 * One request to move a door. Home waits a short while for an answer; once it has been told
 * the request failed, or a newer request replaced it, this one never taps.
 */
class Command internal constructor(
    val slot: Int,
    val desired: DoorPhase,
    internal val seq: Long,
    private val tapBy: Long,
    private val clock: () -> Long,
) {
    val answer = CompletableFuture<Boolean>()

    @Volatile var superseded = false
        private set
    @Volatile private var abandoned = false

    val accepted: Boolean get() = answer.getNow(false)
    val failed: Boolean get() = answer.isDone && !accepted

    @Synchronized fun accept() { answer.complete(true) }

    fun fail() { answer.complete(false) }

    /** The caller stopped waiting. Returns true if the command had been accepted after all. */
    @Synchronized
    fun abandon(): Boolean {
        if (!answer.isDone) {
            abandoned = true
            answer.complete(false)
        }
        return accepted
    }

    @Synchronized
    internal fun supersede() {
        superseded = true
        answer.complete(false)
    }

    /** Asked immediately before every tap. */
    @Synchronized
    fun claimTap(): Boolean = !superseded && !abandoned && (accepted || (!answer.isDone && clock() <= tapBy))
}

/** The newest request for each door that has not finished. */
class CommandBoard(private val clock: () -> Long = System::currentTimeMillis) {
    companion object {
        /** A tap this long after the request still leaves time to see myQ answer before Home gives up. */
        const val TAP_BY_MS = 8_000L
    }

    private val live = HashMap<Int, Command>()
    private var seq = 0L

    /** The command for this request, and whether it is new (false: a repeat of one already running). */
    @Synchronized
    fun submit(slot: Int, desired: DoorPhase): Pair<Command, Boolean> {
        val old = live[slot]
        if (old != null && old.desired == desired && !old.superseded && !old.failed) return old to false
        old?.supersede()
        val c = Command(slot, desired, ++seq, clock() + TAP_BY_MS, clock)
        live[slot] = c
        return c to true
    }

    @Synchronized
    fun finish(c: Command) {
        c.fail()
        if (live[c.slot] === c) live.remove(c.slot)
    }

    /** While a command runs, the target is what was asked for, not what myQ's lagging text implies. */
    @Synchronized
    fun holds(slot: Int): DoorPhase? = live[slot]?.takeIf { !it.failed }?.desired

    @Synchronized
    fun newerThan(c: Command): Boolean = seq > c.seq

    val waiting: Boolean @Synchronized get() = live.isNotEmpty()
}

/** The myQ screen as the runner sees it. */
interface DoorUi {
    /** Brings myQ to its home screen. With no fault, the screen is the home screen. */
    fun open(stop: () -> Boolean): Pair<Screen?, String?>
    fun read(): Screen?
    fun waitHome(ms: Long, stop: () -> Boolean): Screen?
    fun closePopup(): Boolean
    fun tap(at: Box): Boolean
    fun now(): Long
    fun sleep(ms: Long)
}

/** What the runner tells the rest of the agent. */
interface DoorSink {
    fun report(screen: Screen?, fault: String? = null)
    fun fault(fault: String, slot: Int)
    fun log(msg: String)
    fun target(slot: Int, desired: DoorPhase)
    fun obstruction(slot: Int, on: Boolean)
}

/** Carries out one command: at most one tap, and only on a screen it can trust. */
class CommandRunner(private val ui: DoorUi, private val sink: DoorSink, private val board: CommandBoard) {
    companion object {
        private const val ACCEPT_MS = 8_000L
        private const val OPEN_TIMEOUT_MS = 30_000L
        private const val CLOSE_TIMEOUT_MS = 45_000L
        private const val SETTLE_WAIT_MS = 45_000L
    }

    /** A door the agent tapped and has not yet seen arrive. */
    private data class Motion(val name: String?, val start: DoorPhase, val desired: DoorPhase, val restLook: String?, val until: Long)

    private val motions = ConcurrentHashMap<Int, Motion>()

    /**
     * myQ's status line lags a real movement by up to 15 s, while its button animates at once.
     * A tapped door whose button no longer looks at rest is reported as moving.
     */
    fun overlay(s: Screen): Screen {
        if (!s.atHome) return s
        var cards = s.cards
        for ((slot, m) in motions) {
            val c = s.card(m.name) ?: continue
            val p = DoorText.parse(c.status)
            if (ui.now() >= m.until || p == m.desired) { motions.remove(slot); continue }
            if (p != m.start || c.look == m.restLook) continue
            val text = if (m.desired == DoorPhase.OPEN) "Opening" else "Closing"
            cards = cards.map { if (it === c) it.copy(status = text) else it }
        }
        return s.copy(cards = cards)
    }

    private fun home(): Screen? = ui.read()?.takeIf { it.atHome }

    fun run(cmd: Command, name: String?) {
        if (cmd.superseded) return
        val slot = cmd.slot
        val desired = cmd.desired
        val which = name?.let { " \"$it\"" } ?: ""
        val superseded = { cmd.superseded }
        val (first, fault) = ui.open(superseded)
        if (cmd.superseded) return
        if (fault != null || first == null) {
            sink.report(first, fault)
            return
        }
        var screen = overlay(first)
        sink.report(screen)
        val card = screen.card(name) ?: run {
            sink.log(if (name == null) "Not tapping: myQ shows ${screen.cards.size} doors" else "Not tapping: myQ does not show exactly one$which")
            return
        }
        var phase = DoorText.parse(card.status)
        if (phase.isMoving) {
            // A door already in motion: accept now, act once it settles.
            cmd.accept()
            val until = ui.now() + SETTLE_WAIT_MS
            while (phase.isMoving && ui.now() < until && !cmd.superseded) {
                ui.sleep(1000)
                screen = overlay(home() ?: continue)
                phase = DoorText.parse(screen.card(name)?.status)
                sink.report(screen)
            }
            if (cmd.superseded) return
        }
        if (phase == desired) {
            sink.log("Door$which already ${desired.name.lowercase()}; nothing to do")
            sink.target(slot, desired)
            cmd.accept()
            return
        }
        if (phase != DoorPhase.OPEN && phase != DoorPhase.CLOSED) {
            sink.log("Not tapping: door$which state is $phase")
            return
        }
        val start = phase

        // A pop-up or a rename can arrive between reading the card and tapping it; look again right before the tap.
        val now = home() ?: ui.waitHome(10_000L, superseded)?.takeIf { it.atHome } ?: run {
            sink.log("Not tapping: something covers myQ's home screen")
            return
        }
        problemWith(now.cards)?.let { sink.report(now); sink.log("Not tapping: $it"); return }
        val c = now.card(name) ?: run { sink.log("Not tapping: myQ no longer shows exactly one$which"); return }
        if (DoorText.parse(overlay(now).card(name)?.status) != start) {
            sink.log("Not tapping: door$which changed on its own")
            return
        }
        val button = c.button ?: run {
            sink.log("Not tapping: the button for$which is not on myQ's card")
            return
        }
        if (!cmd.claimTap()) {
            sink.log(if (cmd.superseded) "Not tapping: a newer request replaced this one" else "Not tapping: Home was already told this request failed")
            return
        }
        sink.log("Tapping myQ door button$which to ${if (desired == DoorPhase.OPEN) "open" else "close"}")
        if (!ui.tap(button)) {
            sink.log("Tap gesture was not delivered")
            return
        }
        val timeout = if (desired == DoorPhase.OPEN) OPEN_TIMEOUT_MS else CLOSE_TIMEOUT_MS
        motions[slot] = Motion(name, start, desired, c.look, ui.now() + timeout)

        // myQ answers a tap by animating the button at once; its status line can lag 10 s or more.
        // There is never a second tap: on a door that is already moving it would stop or reverse it.
        val acceptUntil = ui.now() + ACCEPT_MS
        var ok = false
        while (!ok && ui.now() < acceptUntil) {
            ui.sleep(300)
            val s = ui.read() ?: continue
            if (!s.atHome) { ui.closePopup(); continue }
            val cc = s.card(name) ?: continue
            val p = DoorText.parse(cc.status)
            ok = cc.button == null || p.isMoving || p == desired || cc.look != c.look
        }
        if (!ok) {
            sink.log("myQ did not accept the tap")
            return
        }
        // A request that replaced this one during the tap owns the target now.
        if (!cmd.superseded) sink.target(slot, desired)
        cmd.accept()
        home()?.let { sink.report(overlay(it)) }

        val until = ui.now() + timeout
        var sawClosing = false
        while (ui.now() < until) {
            if (board.newerThan(cmd)) return // a later request is waiting; the scheduled checks keep watching
            ui.sleep(1000)
            val raw = home() ?: continue
            if (DoorText.parse(raw.card(name)?.status) == DoorPhase.CLOSING) sawClosing = true
            val s = overlay(raw)
            val p = DoorText.parse((s.card(name) ?: continue).status)
            if (p != DoorPhase.UNKNOWN) sink.report(s)
            if (p == desired) {
                sink.log("Door$which reached ${desired.name.lowercase()}")
                if (desired == DoorPhase.CLOSED) sink.obstruction(slot, false)
                return
            }
        }
        val last = home()
        val p = DoorText.parse(last?.card(name)?.status)
        sink.log("Door$which did not reach ${desired.name.lowercase()} in ${timeout / 1000}s; myQ says \"${last?.card(name)?.status}\"")
        if (desired == DoorPhase.CLOSED && sawClosing && p == DoorPhase.OPEN) sink.obstruction(slot, true)
        if (last != null && p != DoorPhase.UNKNOWN) sink.report(last) else sink.fault("Door did not finish moving", slot)
    }
}
