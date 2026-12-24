package org.humanshaped.garageagent

/**
 * What the setup screen and the notification say, decided from plain values with no Android in it,
 * so that a row's status, words, and buttons come from one place and can be tested.
 */

sealed class Status {
    object Done : Status()
    /** A person has to act, and there is a button or a written step for it. */
    object NeedsYou : Status()
    /** The agent is fixing it. */
    object Working : Status()
    /** Blocked until an earlier step is done. */
    data class Waiting(val step: Int) : Status()

    val words: String get() = when (this) {
        Done -> "Done"
        NeedsYou -> "Needs you"
        Working -> "Working"
        is Waiting -> "After step $step"
    }
}

enum class Act {
    GET_MYQ, OPEN_MYQ, SIGN_IN, PLAY_STORE, AUTO_UPDATE_OFF, ABOUT_PHONE, DEV_OPTIONS,
    ALLOW_NOTIFICATIONS, PAIR, CANCEL_PAIRING, GRANT, BATTERY_SETTINGS, ACCESSIBILITY_SETTINGS,
    START, CHECK_NOW, SAME_DOOR, DIFFERENT_DOOR, REMOVE_DOOR, DISCONNECT_HOME,
}

/** A button. [spoken] is what a screen reader says, where the label alone does not name the thing. */
data class Action(val act: Act, val label: String, val spoken: String = label, val enabled: Boolean = true)

/** A shell job the person started from the checklist. */
enum class Job { PERMISSIONS, DISPLAY }

data class Step(
    val number: Int,
    val name: String,
    val status: Status,
    val why: String,
    val detail: String = "",
    val actions: List<Action> = emptyList(),
    /** Asked between the first button and the ones that answer it. */
    val question: String? = null,
    /** Something still to do that does not stop the door from working. */
    val note: String? = null,
    val code: String? = null,
) {
    val title get() = "$number. $name"
    val spokenTitle get() = "$name, ${status.words.replaceFirstChar { it.lowercase() }}"
}

data class Model(val headline: String, val checked: String?, val steps: List<Step>) {
    /** The one thing to do now, shown at the top with its own button. */
    val next: Step? get() = steps.firstOrNull { it.status == Status.NeedsYou }
    val toFix: Int get() = steps.count { it.status == Status.NeedsYou }
    val allDone: Boolean get() = steps.all { it.status == Status.Done }
    val calm: String get() =
        if (allDone) "Everything is working. You can close this app; it keeps running on its own."
        else "Garage Agent is working on it. There is nothing for you to do yet."
}

data class DoorInput(val slot: Int, val label: String, val snapshot: DoorSnapshot, val isTest: Boolean = false)

/** Everything the checklist is decided from. The defaults are a phone where everything works. */
data class Inputs(
    val now: Long = 0L,
    val myqVersion: String? = "5.326",
    val signedOut: Boolean = false,
    val autoUpdateAnswered: Boolean = true,
    val devOptionsOn: Boolean = true,
    val wirelessDebuggingOn: Boolean = true,
    val notificationsAllowed: Boolean = true,
    val hasKey: Boolean = true,
    /** Set only by a successful pairing or shell exchange; a key file alone proves nothing. */
    val pairingConfirmed: Boolean = true,
    val shellOk: Boolean? = true,
    val pairing: PairingFlow.Step = PairingFlow.Step.IDLE,
    val pairingMessage: String = "",
    val secureSettings: Boolean = true,
    val accessibilityOn: Boolean = true,
    val batteryExempt: Boolean = true,
    val driverRunning: Boolean = true,
    val hiddenDisplay: Boolean = true,
    val busy: Job? = null,
    val grantFailed: Boolean = false,
    val startFailed: Boolean = false,
    val doors: List<DoorInput> = listOf(DoorInput(0, "Garage", DoorSnapshot(DoorPhase.CLOSED, "Closed", now))),
    val screenProblem: String? = null,
    /** The old door's name and the new one's, when a rename is suspected. */
    val rename: Pair<String, String>? = null,
    /** A door myQ stopped showing long enough ago to offer removing it. */
    val removable: String? = null,
    val checking: Boolean = false,
    val homeDevices: Int = 1,
    val pairingLost: Boolean = false,
    val setupCode: String = "000-00-000",
)

const val SECURE_SETTINGS = "secure settings"
const val ACCESSIBILITY = "accessibility service"
const val BATTERY = "battery exemption"
const val NOT_CHECKED = "Not checked yet"

/** What is still missing after a grant: the shell answering proves nothing about what it granted. */
fun stillMissing(run: () -> String?, check: () -> List<String>): List<String> {
    val out = run()
    val missing = check()
    return if (out?.contains("granted") == true) missing else missing.ifEmpty { listOf("wireless debugging") }
}

fun buildChecklist(i: Inputs): Model {
    val paired = i.hasKey && i.pairingConfirmed
    val shellBroken = paired && i.shellOk == false
    val shellReady = paired && !shellBroken
    val idle = i.busy == null
    val steps = mutableListOf<Step>()
    steps += myqStep(i)
    steps += wirelessStep(i, paired)
    steps += pairStep(i, paired, shellBroken, idle)
    steps += permissionStep(i, shellReady, idle)
    steps += displayStep(i, shellReady, idle)
    steps += doorStep(i, shellReady, idle)
    steps += homeStep(i, steps)

    val real = i.doors.filter { !it.isTest }
    val words = real.map { headlineWords(it.snapshot, i.now) }
    val seen = real.map { it.snapshot.seenAt }.filter { it > 0 }
    val toFix = steps.count { it.status == Status.NeedsYou }
    val headline = if (seen.isEmpty()) {
        if (toFix > 0) "Let's set up your garage door" else "Waiting for the first reading"
    } else {
        val state = when {
            real.size == 1 -> words.first().let { if (it.startsWith("last seen")) it.replaceFirstChar { c -> c.uppercase() } else "Door $it" }
            words.distinct().size == 1 && !words.first().startsWith("last seen") ->
                (if (real.size == 2) "Both doors " else "All ${real.size} doors ") + words.first()
            else -> real.zip(words).joinToString(" · ") { (d, w) -> "${d.label} $w" }
        }
        state + if (toFix > 0) " · $toFix to fix" else ""
    }
    // The oldest reading, so the line is never newer than any door the headline speaks for.
    val checked = seen.minOrNull()?.let { "Checked ${agoWords(it, i.now)}" }
    return Model(headline, checked, steps)
}

private fun myqStep(i: Inputs): Step {
    val why = "The agent works the official myQ app for you, so myQ must be installed and signed in on this phone."
    val open = Action(Act.OPEN_MYQ, "Open myQ")
    return when {
        i.myqVersion == null -> Step(1, "myQ app", Status.NeedsYou, why, "myQ is not installed.", listOf(Action(Act.GET_MYQ, "Get myQ")))
        i.signedOut -> Step(1, "myQ app", Status.NeedsYou, why, "myQ is signed out.", listOf(Action(Act.SIGN_IN, "Open myQ to sign in")))
        !i.autoUpdateAnswered -> Step(
            1, "myQ app", Status.Done, why, "Installed (version ${i.myqVersion}).",
            listOf(
                Action(Act.PLAY_STORE, "Open Play Store", "Open myQ in the Play Store"),
                Action(Act.AUTO_UPDATE_OFF, "I turned it off", "I turned off auto-update for myQ"),
                open,
            ),
            note = "Turn off auto-update for myQ",
        )
        else -> Step(1, "myQ app", Status.Done, why, "Installed (version ${i.myqVersion}).", listOf(open))
    }
}

private fun wirelessStep(i: Inputs, paired: Boolean): Step {
    val why = "An Android developer setting. The agent connects to it from inside the phone to give itself permissions and to restart its private myQ screen after a reboot. It works only on Wi-Fi."
    fun step(status: Status, detail: String, vararg actions: Action) = Step(2, "Wireless debugging", status, why, detail, actions.toList())
    return when {
        i.wirelessDebuggingOn -> step(Status.Done, "On.")
        paired && i.secureSettings -> step(Status.Done, "Off. The agent turns it on when it needs it.")
        !i.devOptionsOn -> step(
            Status.NeedsYou, "First turn on Developer options: Settings > About phone > tap Build number seven times. Then come back.",
            Action(Act.ABOUT_PHONE, "Open About phone"),
        )
        else -> step(
            Status.NeedsYou, "Open Developer options > Wireless debugging and turn it on. Choose \"Always allow on this network\".",
            Action(Act.DEV_OPTIONS, "Open Developer options"),
        )
    }
}

private fun pairStep(i: Inputs, paired: Boolean, shellBroken: Boolean, idle: Boolean): Step {
    val why = "Gives the agent its own key to wireless debugging, the same way a computer pairs, except the computer is this phone. You can remove it any time in Wireless debugging's paired devices (\"garage-agent\")."
    fun step(status: Status, detail: String, vararg actions: Action) = Step(3, "Pair the agent", status, why, detail, actions.toList())
    val pair = Action(Act.PAIR, "Pair", "Pair the agent", enabled = idle)
    val waiting = i.pairing == PairingFlow.Step.WAITING_FOR_DIALOG || i.pairing == PairingFlow.Step.WAITING_FOR_CODE
    val working = i.pairing == PairingFlow.Step.PAIRING || i.pairing == PairingFlow.Step.GRANTING && !paired
    val failed = i.pairing == PairingFlow.Step.FAILED
    return when {
        waiting -> step(Status.NeedsYou, i.pairingMessage, Action(Act.CANCEL_PAIRING, "Cancel pairing"))
        working -> step(Status.Working, i.pairingMessage)
        paired && !shellBroken -> if (failed) step(Status.Done, "Paired.", pair) else step(Status.Done, "Paired.")
        !i.notificationsAllowed -> step(
            Status.NeedsYou, "Notifications are off. The code goes in one.",
            Action(Act.ALLOW_NOTIFICATIONS, "Allow notifications"),
        )
        failed -> step(Status.NeedsYou, i.pairingMessage, pair)
        shellBroken -> step(Status.NeedsYou, "The agent could not use wireless debugging (it is off, or the pairing was removed). Pair again.", pair)
        else -> step(Status.NeedsYou, "Tap Pair, then type Android's six-digit code into the notification.", pair)
    }
}

private fun permissionStep(i: Inputs, shellReady: Boolean, idle: Boolean): Step {
    val why = "The agent reads and presses myQ's button through an accessibility service, and stays awake through a battery exemption. Pairing grants these for you."
    fun step(status: Status, detail: String, vararg actions: Action) = Step(4, "Permissions", status, why, detail, actions.toList())
    val missing = buildList {
        if (!i.secureSettings) add(SECURE_SETTINGS)
        if (!i.accessibilityOn) add(ACCESSIBILITY)
        if (!i.batteryExempt) add(BATTERY)
    }
    return when {
        i.busy == Job.PERMISSIONS || i.pairing == PairingFlow.Step.GRANTING -> step(
            Status.Working, "Granting permissions.", Action(Act.GRANT, "Granting...", "Granting permissions", enabled = false),
        )
        missing.isNotEmpty() && !shellReady -> step(Status.Waiting(3), "Pairing grants these.")
        missing.isNotEmpty() && i.grantFailed -> step(
            Status.NeedsYou, "Still missing: ${missing.joinToString(", ")}.",
            *listOfNotNull(
                Action(Act.GRANT, "Try again", "Try granting permissions again", enabled = idle),
                when {
                    BATTERY in missing -> Action(Act.BATTERY_SETTINGS, "Open battery settings")
                    ACCESSIBILITY in missing -> Action(Act.ACCESSIBILITY_SETTINGS, "Open accessibility settings")
                    else -> null
                },
            ).toTypedArray(),
        )
        missing.isNotEmpty() -> step(
            Status.NeedsYou, "Missing: ${missing.joinToString(", ")}.", Action(Act.GRANT, "Grant", "Grant permissions", enabled = idle),
        )
        !i.driverRunning -> step(Status.Working, "Granted, but the accessibility service has not started yet. It retries on its own within a minute.")
        else -> step(Status.Done, "All granted.")
    }
}

private fun displayStep(i: Inputs, shellReady: Boolean, idle: Boolean): Step {
    val why = "myQ runs on a hidden screen only the agent can see, so this phone's own screen is never taken over."
    fun step(status: Status, detail: String, vararg actions: Action) = Step(5, "Private myQ screen", status, why, detail, actions.toList())
    val start = Action(Act.START, "Start", "Start the private myQ screen", enabled = idle)
    return when {
        i.hiddenDisplay -> step(Status.Done, "Running.")
        i.busy == Job.DISPLAY -> step(Status.Working, "Starting the private screen.", Action(Act.START, "Starting...", "Starting the private myQ screen", enabled = false))
        !shellReady -> step(Status.Waiting(3), "Starts after the agent is paired.")
        i.startFailed -> step(
            Status.NeedsYou, "It did not start. Check that this phone is on Wi-Fi.",
            Action(Act.START, "Try again", "Try starting the private myQ screen again", enabled = idle),
        )
        else -> step(Status.Working, "Not running. The agent restarts it on its own within a minute or two; Start tries now.", start)
    }
}

private fun doorStep(i: Inputs, shellReady: Boolean, idle: Boolean): Step {
    val why = "The agent checks myQ every minute and tells Apple Home. Each door is matched by its name in myQ, so the right door always moves. A reading it cannot trust shows in Home as No Response, never as a guess."
    val real = i.doors.filter { !it.isTest }
    val name = if (real.size > 1) "Doors" else "Door reading"
    fun step(status: Status, detail: String, actions: List<Action> = emptyList(), question: String? = null) =
        Step(6, name, status, why, detail, actions, question)
    val readings = i.doors.joinToString("\n") { d ->
        val x = d.snapshot
        (if (real.size > 1 || d.isTest) "${d.label}: " else "Last reading: ") + when {
            x.fault != null -> "problem: ${x.fault.trimEnd('.')}."
            x.seenAt == 0L -> "no reading yet."
            else -> "${x.phase.name.lowercase()}, ${agoWords(x.seenAt, i.now)}."
        }
    }
    val check =
        if (i.checking) Action(Act.CHECK_NOW, "Checking...", "Checking the door", enabled = false)
        else Action(Act.CHECK_NOW, "Check now", "Check the door now")
    if (i.myqVersion == null || i.signedOut) return step(Status.Waiting(1), "Waiting for myQ.")
    if (!i.hiddenDisplay && !shellReady) return step(Status.Waiting(3), "")
    if (!i.driverRunning) return step(Status.Waiting(4), "")
    if (!i.hiddenDisplay) return step(
        Status.Waiting(5), "The private myQ screen is not running.\n$readings",
        listOf(Action(Act.START, "Start", "Start the private myQ screen", enabled = idle)),
    )
    val answers = buildList {
        add(check)
        if (i.rename != null) {
            add(Action(Act.SAME_DOOR, "Same door"))
            add(Action(Act.DIFFERENT_DOOR, "Different door"))
        }
        if (i.removable != null) add(Action(Act.REMOVE_DOOR, "Remove ${i.removable} from Apple Home"))
    }
    val question = i.rename?.let { (old, new) -> "Is $new the old $old?" }
    val fresh = i.screenProblem == null && real.all { it.snapshot.fault == null && it.snapshot.seenAt > 0 && i.now - it.snapshot.seenAt < READING_FRESH_MS }
    val detail = (listOfNotNull(i.screenProblem) + readings).joinToString("\n")
    val status = when {
        i.rename != null || i.removable != null || i.screenProblem != null -> Status.NeedsYou
        fresh -> Status.Done
        real.all { it.snapshot.seenAt == 0L && it.snapshot.fault in setOf(null, NOT_CHECKED) } -> Status.Working
        else -> Status.NeedsYou
    }
    return step(status, detail, answers, question)
}

private fun homeStep(i: Inputs, earlier: List<Step>): Step {
    val why = "Add the door in the Home app on your iPhone, then add it to Control Center or the lock screen. Remote use needs a Home hub (Apple TV or HomePod)."
    fun step(status: Status, detail: String, actions: List<Action> = emptyList(), code: String? = null) =
        Step(7, "Apple Home", status, why, detail, actions, code = code)
    if (i.homeDevices > 0) return step(
        Status.Done,
        "Your Home is connected (${i.homeDevices} device${if (i.homeDevices == 1) "" else "s"}). Add a door in myQ and it shows up in Home on its own.",
        listOf(Action(Act.DISCONNECT_HOME, "Disconnect Apple Home")),
    )
    val blocker = earlier.firstOrNull { it.status != Status.Done }
    if (blocker != null) return step(Status.Waiting(blocker.number), "")
    val lost = if (i.pairingLost) "The saved pairing was damaged. Remove the old door in the Home app first. " else ""
    return step(
        Status.NeedsYou,
        lost + "In the Home app: + > Add Accessory > More options > Garage Door > Add Anyway, then enter this code.",
        code = i.setupCode,
    )
}

// ---- The permanent notification ----

data class Notice(val title: String, val text: String, val trouble: Boolean)

/** What the notification may claim: it says the door's state only while the door can be read. */
fun notificationText(i: Inputs, since: Long?, clock: (Long) -> String): Notice {
    val model = buildChecklist(i)
    model.next?.let { step ->
        // The door step lists every reading, so say what is asked or which one failed, not the first line.
        val lines = step.detail.lines()
        val text = step.question ?: lines.firstOrNull { "problem:" in it } ?: lines.first()
        return Notice("Garage Agent needs you", text, true)
    }
    val real = i.doors.filter { !it.isTest }
    real.firstNotNullOfOrNull { d -> d.snapshot.fault?.takeIf { it != NOT_CHECKED } }
        ?.let { return Notice("Garage Agent cannot read the door", it, true) }
    val words = real.map { headlineWords(it.snapshot, i.now) }
    if (words.any { it == "unknown" || it.startsWith("last seen") }) return Notice("Checking the door", "Tap to see how it is going.", false)
    val title =
        if (words.size == 1) "Door ${words.first()}"
        else real.zip(words).joinToString(" · ") { (d, w) -> "${d.label} $w" }
    return Notice(title, since?.takeIf { it > 0 }?.let { "Since ${clock(it)}" } ?: "Tap for details.", false)
}
