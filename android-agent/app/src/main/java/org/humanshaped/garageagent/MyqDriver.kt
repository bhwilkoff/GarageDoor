package org.humanshaped.garageagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.app.ActivityOptions
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Operates the official myQ app the way a person would: bring it forward,
 * read the door's status line, tap the door button, watch the result, and
 * hand the screen back to whatever app was in front before.
 */
class MyqDriver(private val service: AgentService) {
    companion object {
        const val MYQ = "com.chamberlain.android.liftmaster.myq"
        private const val STATUS_ID = "device_status"
        private const val NAME_ID = "device_name"
        private const val BUTTON_ID = "device_state_icon"
        private const val BUTTON_DESC = "device state icon"
        private const val INTERRUPTED = "Interrupted by a newer request"
        private const val HOME_TAB_ID = "$MYQ:id/bottom_nav_tab_1"
    }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "myq-driver") }
    val busy = AtomicBoolean(false)

    private val ui = object : DoorUi {
        override fun open(stop: () -> Boolean) = openSession(stop)
        override fun read() = readScreen()
        override fun waitHome(ms: Long, stop: () -> Boolean) = waitForDoor(ms, stop)
        override fun closePopup() = this@MyqDriver.closePopup()
        override fun tap(at: Box) = this@MyqDriver.tap(at.x, at.y)
        override fun now() = System.currentTimeMillis()
        override fun sleep(ms: Long) = Thread.sleep(ms)
    }

    private val sink = object : DoorSink {
        override fun report(screen: Screen?, fault: String?) = this@MyqDriver.report(screen, fault)
        override fun fault(fault: String, slot: Int) = Agent.reportFault(fault, slot)
        override fun log(msg: String) = Agent.log(msg)
        override fun target(slot: Int, desired: DoorPhase) = Agent.setTarget(slot, if (desired == DoorPhase.OPEN) 0 else 1)
        override fun obstruction(slot: Int, on: Boolean) = Agent.setObstruction(slot, on)
    }

    private val runner = CommandRunner(ui, sink, Agent.commands)

    // ---- Reading the screen ----

    /** The hidden display DisplayHost runs myQ on, if it exists. */
    fun hiddenDisplayId(): Int? = service.getSystemService(DisplayManager::class.java).displays
        .firstOrNull { it.name == DisplayHost.DISPLAY_NAME }?.displayId

    /** Every window on the hidden display, topmost first; a pop-up hides the windows under it from accessibility. */
    private fun hiddenWindows(id: Int): List<AccessibilityWindowInfo> =
        runCatching { service.windowsOnAllDisplays.get(id) }.getOrNull().orEmpty().sortedByDescending { it.layer }

    private fun myqRoot(): AccessibilityNodeInfo? {
        val hidden = hiddenDisplayId()
        if (hidden != null) {
            return hiddenWindows(hidden).mapNotNull { it.root }.firstOrNull { it.packageName == MYQ }
        }
        val fromWindows = runCatching { service.windows }.getOrNull().orEmpty()
            .mapNotNull { it.root }.firstOrNull { it.packageName == MYQ }
        return fromWindows ?: service.rootInActiveWindow?.takeIf { it.packageName == MYQ }
    }

    private fun box(n: AccessibilityNodeInfo): Box = Rect().also { n.getBoundsInScreen(it) }.let { Box(it.centerX(), it.centerY()) }

    private fun idOf(n: AccessibilityNodeInfo) = n.viewIdResourceName?.substringAfter(":id/")

    /**
     * A door's name, status, and button sit side by side in one card. Reading them
     * from the same card is what keeps one door's button from being matched to
     * another door's status.
     */
    private fun cardAround(status: AccessibilityNodeInfo): Card {
        val parent = status.parent
        var name: String? = null
        var button: Box? = null
        val looks = mutableListOf<String>()
        fun look(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 2) return
            val id = idOf(n)
            if (name == null && id == NAME_ID) name = n.text?.toString()?.trim()?.ifEmpty { null }
            if (button == null && (id == BUTTON_ID || n.contentDescription?.toString() == BUTTON_DESC)) button = box(n)
            if (id != NAME_ID && id != STATUS_ID) {
                val bits = listOfNotNull(id, n.contentDescription?.toString(), n.stateDescription?.toString(), n.text?.toString())
                if (bits.isNotEmpty()) looks.add(bits.joinToString("/"))
            }
            for (i in 0 until n.childCount) look(n.getChild(i), depth + 1)
        }
        if (parent != null) for (i in 0 until parent.childCount) look(parent.getChild(i), 0)
        return Card(name, status.text?.toString(), button, looks.joinToString(" ").ifEmpty { null })
    }

    fun readScreen(): Screen? {
        // myQ's home screen sends no change events while a door moves, so cached nodes go stale; read fresh.
        service.clearCache()
        val root = myqRoot() ?: return null
        val cards = mutableListOf<Card>()
        var homeTab: Box? = null
        val texts = mutableListOf<String>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60) return
            val id = idOf(n)
            if (id == STATUS_ID) cards.add(cardAround(n))
            if (homeTab == null && n.viewIdResourceName == HOME_TAB_ID) homeTab = box(n)
            n.text?.toString()?.takeIf { it.isNotBlank() && texts.size < 40 }?.let { texts.add(it) }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return Screen(cards, homeTab, texts)
    }

    /**
     * The structure of myQ's screen as indented lines: view id (without the package),
     * class, whether it is clickable, and door states (other text is masked). For Share
     * report and for adapting to myQ layouts the author has not seen.
     */
    fun outline(maxLines: Int = 120): String {
        val root = myqRoot() ?: return "(myQ is not on screen)"
        val out = StringBuilder()
        var lines = 0
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40 || lines >= maxLines) return
            val id = n.viewIdResourceName?.substringAfter(":id/")
            val cls = n.className?.toString()?.substringAfterLast('.')
            val desc = n.contentDescription?.toString()?.let { Redact.screenText(it) }
            val text = n.text?.toString()?.let { Redact.screenText(it) }
            val b = Rect().also { n.getBoundsInScreen(it) }
            val parts = listOfNotNull(cls, id?.let { "#$it" }, desc?.let { "desc=\"$it\"" }, text?.let { "\"$it\"" },
                if (n.isClickable) "click" else null, if (n.isScrollable) "scroll" else null, "[${b.left},${b.top},${b.right},${b.bottom}]")
            out.append("  ".repeat(depth)).append(parts.joinToString(" ")).append('\n')
            lines++
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return out.toString()
    }

    @Volatile private var outlineLogged = false

    /** Hands a reading to the agent: every door card, or the reason no doors could be read. */
    private fun report(s: Screen?, fault: String? = null) {
        if (!outlineLogged && s?.atHome == true) {
            outlineLogged = true
            outline().lines().forEach { android.util.Log.d("GarageAgentOutline", it) }
        }
        when {
            fault != null -> Agent.reportFault(fault)
            s == null || !s.atHome -> Agent.reportFault("myQ did not show the door")
            else -> Agent.reportCards(s.cards)
        }
    }


    /** Passive reading while myQ happens to be on screen. */
    fun passiveRead() {
        if (busy.get()) return
        worker.execute {
            if (busy.get()) return@execute
            val s = readScreen() ?: return@execute
            if (s.atHome) report(runner.overlay(s))
        }
    }

    // ---- Moving between apps ----

    private fun myqInFront(): Boolean = service.rootInActiveWindow?.packageName == MYQ

    private fun ensureAwake(): String? {
        val pm = service.getSystemService(PowerManager::class.java)
        if (!pm.isInteractive) {
            Agent.log("Screen is off; waking it")
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "garage-agent:wake")
            wl.acquire(60_000L)
            Thread.sleep(1000)
        }
        val km = service.getSystemService(KeyguardManager::class.java)
        if (km.isKeyguardLocked) return "The Pixel is locked"
        if (!pm.isInteractive) return "The Pixel screen is off"
        return null
    }

    private fun launchMyq(): Boolean {
        val intent = service.packageManager.getLaunchIntentForPackage(MYQ) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        service.startActivity(intent)
        return true
    }

    /** Brings myQ forward on the hidden display; [fresh] throws away whatever screen its task was on. */
    private fun launchOnHidden(id: Int, fresh: Boolean = false): Boolean {
        val intent = service.packageManager.getLaunchIntentForPackage(MYQ) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (fresh) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return runCatching {
            service.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle())
        }.onFailure { Agent.log("Could not start myQ on the hidden display: ${it.message}") }.isSuccess
    }

    /** Waits for a door on the hidden display, tapping myQ's Home tab whenever it shows one. */
    private fun waitForDoor(ms: Long, stop: () -> Boolean): Screen? {
        val deadline = System.currentTimeMillis() + ms
        var screen: Screen? = null
        while (System.currentTimeMillis() < deadline && !stop()) {
            Thread.sleep(400)
            screen = readScreen()
            if (screen?.atHome == true) return screen
            if (closePopup()) continue
            screen?.homeTab?.let { tap(it.x, it.y) }
        }
        return screen
    }

    // ---- Pop-ups ----

    /**
     * Buttons that close a pop-up without agreeing to anything, best first. A label must match
     * whole, so "Yes, rate it now" or "No, send feedback" never match "no" or "rate".
     */
    private val dismissLabels = listOf(
        "dismiss", "not now", "no thanks", "no, thanks", "maybe later", "remind me later", "ask me later",
        "later", "skip", "cancel", "close", "got it", "ok", "okay", "done", "continue", "wait",
    )

    /** Next to a door, only labels that can never mean "go ahead": no "ok" on a "Close the door?" question. */
    private val safeNearDoor = listOf(
        "dismiss", "not now", "no thanks", "no, thanks", "maybe later", "remind me later", "ask me later", "later", "skip", "cancel",
    )
    private val doorWords = Regex("\\b(door|garage|gate|opener)s?\\b", RegexOption.IGNORE_CASE)

    private fun label(n: AccessibilityNodeInfo): String? =
        (n.text ?: n.contentDescription)?.toString()?.trim()?.trimEnd('.', '!')?.lowercase()?.ifEmpty { null }

    @Volatile private var lastPopupClose = 0L
    private val popupsClosed = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * Closes whatever covers myQ's home screen on the hidden display (a rating request, a promotion,
     * a what's-new card, an "app isn't responding" box) by its dismiss button. Never runs on myQ's
     * home screen itself, so a door button is never in reach. Returns true when it tapped something.
     */
    private fun closePopup(): Boolean {
        val id = hiddenDisplayId() ?: return false
        if (System.currentTimeMillis() - lastPopupClose < 1200L) return false
        for (window in hiddenWindows(id)) {
            val root = window.root ?: continue
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            val texts = mutableListOf<String>()
            var home = false
            fun walk(n: AccessibilityNodeInfo?, depth: Int) {
                if (n == null || depth > 40) return
                if (n.viewIdResourceName == HOME_TAB_ID) home = true
                nodes.add(n)
                n.text?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
                for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
            }
            walk(root, 0)
            if (home && nodes.any { idOf(it) == STATUS_ID }) return false
            val allowed = if (texts.any { doorWords.containsMatchIn(it) }) safeNearDoor else dismissLabels
            val target = allowed.firstNotNullOfOrNull { want -> nodes.firstOrNull { label(it) == want && it.isVisibleToUser } } ?: continue
            val title = texts.firstOrNull { label(target) != it.trim().lowercase() }?.take(60) ?: window.title?.toString() ?: root.packageName
            lastPopupClose = System.currentTimeMillis()
            val n = popupsClosed.merge("$title", 1, Int::plus) ?: 1
            if (n <= 3 || n % 50 == 0) Agent.log("Closing a pop-up over myQ (\"$title\") with \"${target.text ?: target.contentDescription}\"" + if (n > 1) " (seen $n times)" else "")
            var clickable: AccessibilityNodeInfo? = target
            var hops = 0
            while (clickable != null && !clickable.isClickable && hops < 4) { clickable = clickable.parent; hops++ }
            if (clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
            val b = Rect().also { target.getBoundsInScreen(it) }
            return tap(b.centerX(), b.centerY())
        }
        return false
    }

    /** [closePopup] without waiting out its pause between taps. */
    private fun closePopupNow(): Boolean { lastPopupClose = 0L; return closePopup() }

    /** Android's Back key on the hidden display: closes a pop-up with no button the agent knows, or backs out of a screen. */
    private fun pressBack(id: Int): Boolean =
        AdbSelf.shell(service, "input -d $id keyevent KEYCODE_BACK && echo back")?.contains("back") == true

    private fun signedOut(s: Screen?): Boolean {
        val t = s?.texts?.map { it.trim().lowercase() } ?: return false
        return t.any { it == "password" || it.startsWith("password") } && t.any { it == "sign in" || it == "log in" || it == "login" }
    }

    private fun seen(s: Screen?) = if (s == null) "myQ is not on the hidden display" else "myQ shows ${s.texts.take(12)}"

    @Volatile private var lastForceRestart = 0L
    @Volatile private var lastDisplayRestart = 0L

    /**
     * Accessibility only follows displays created while the service is connected. After the agent
     * restarts (an update, a crash, a rebind) the old hidden display stays invisible to it for good.
     */
    private fun displayTracked(id: Int): Boolean =
        runCatching { service.windowsOnAllDisplays.get(id) }.getOrNull()?.isNotEmpty() == true

    private fun restartHiddenDisplay(id: Int, stop: () -> Boolean): Pair<Screen?, String?> {
        val now = System.currentTimeMillis()
        if (now - lastDisplayRestart < 2 * 60_000L) return null to "The agent cannot see its hidden display"
        lastDisplayRestart = now
        Agent.log("The agent cannot see its hidden display (#$id); making a new one")
        AdbSelf.shell(service, "pkill -f ${DisplayHost::class.java.name}; echo stopped")
        val deadline = System.currentTimeMillis() + 10_000L
        while (hiddenDisplayId() != null && System.currentTimeMillis() < deadline) Thread.sleep(300)
        if (!AdbSelf.startDisplayHost(service)) return null to "Could not restart the hidden display"
        val screen = waitForDoor(30_000L, stop)
        if (screen?.atHome == true) { Agent.log("New hidden display shows the door"); return screen to null }
        Agent.log("New hidden display has no door yet (${seen(screen)})")
        return screen to "myQ did not show the door"
    }

    /**
     * Hidden display: myQ is already there, always unlocked; nothing on the real screen changes.
     * When myQ is on some other screen, each step is stronger than the last: its Home tab, a fresh
     * start of its screen, then a force-stop and cold start (what a person does by hand). Without
     * the last two, a screen with no Home tab left the door unreadable for 17 hours (2026-11-27).
     */
    private fun openHiddenSession(id: Int, stop: () -> Boolean): Pair<Screen?, String?> {
        var screen = readScreen()
        if (screen?.atHome == true) return screen to null
        if (!displayTracked(id)) return restartHiddenDisplay(id, stop)
        if (screen == null) launchOnHidden(id)
        screen = waitForDoor(8_000L, stop)
        if (screen?.atHome == true) return screen to null
        if (stop()) return screen to INTERRUPTED

        repeat(2) {
            if (screen == null || stop()) return@repeat
            Agent.log("No door on the hidden display (${seen(screen)}); pressing Back")
            if (!pressBack(id)) return@repeat
            screen = waitForDoor(3_000L, stop)
            if (screen?.atHome == true) { Agent.log("myQ is back on its home screen"); return screen to null }
        }

        if (stop()) return screen to INTERRUPTED
        if (signedOut(screen)) {
            Agent.log("myQ is signed out (${seen(screen)}); someone has to sign in to myQ on the Pixel")
            return screen to "myQ is signed out on the Pixel"
        }

        Agent.log("No door on the hidden display (${seen(screen)}); starting myQ's screen fresh")
        launchOnHidden(id, fresh = true)
        screen = waitForDoor(20_000L, stop)
        if (screen?.atHome == true) { Agent.log("myQ is back on its home screen"); return screen to null }

        if (stop()) return screen to INTERRUPTED
        val now = System.currentTimeMillis()
        if (now - lastForceRestart > 5 * 60_000L) {
            lastForceRestart = now
            Agent.log("Still no door (${seen(screen)}); force-stopping and restarting myQ")
            val out = AdbSelf.shell(service, "am force-stop $MYQ && am start --display $id -n $MYQ/${DisplayHost.MYQ_SPLASH} >/dev/null && echo restarted")
            if (out?.contains("restarted") != true) Agent.log("Could not restart myQ through wireless debugging")
            screen = waitForDoor(30_000L, stop)
            if (screen?.atHome == true) { Agent.log("myQ is back after a restart"); return screen to null }
        }
        Agent.log("Hidden display has no myQ door (${seen(screen)})")
        return screen to "myQ did not show the door"
    }

    private fun openSession(stop: () -> Boolean): Pair<Screen?, String?> {
        hiddenDisplayId()?.let { return openHiddenSession(it, stop) }
        ensureAwake()?.let { return null to it }
        if (!myqInFront() && !launchMyq()) return null to "myQ is not installed"
        val deadline = System.currentTimeMillis() + 12_000L
        var relaunched = false
        var screen: Screen? = null
        while (System.currentTimeMillis() < deadline && !stop()) {
            screen = readScreen()
            if (screen?.atHome == true) break
            screen?.homeTab?.let { tap(it.x, it.y) }
            if (screen == null && !relaunched && System.currentTimeMillis() > deadline - 8_000L) {
                launchMyq(); relaunched = true
            }
            Thread.sleep(400)
        }
        if (screen?.atHome != true) {
            Agent.log("myQ screen without a door. Visible text: ${screen?.texts?.take(12)}")
            return screen to "myQ did not show the door"
        }
        // myQ redraws from the network shortly after it comes forward; wait for two matching reads.
        Thread.sleep(1500)
        var last: Screen = readScreen()?.takeIf { it.atHome } ?: screen!!
        repeat(4) {
            Thread.sleep(900)
            val next = readScreen()?.takeIf { it.atHome } ?: return@repeat
            if (next.signature == last.signature) return next to null
            last = next
        }
        return last to null
    }

    private fun returnTo(previous: String?) {
        val home = service.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            ?.activityInfo?.packageName
        val launch = previous?.takeIf { it != home }?.let { service.packageManager.getLaunchIntentForPackage(it) }
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { service.startActivity(launch) }.onFailure { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) }
        } else {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        }
    }

    /** Its own thread, so a caller blocking the main thread can never starve the gesture's result. */
    private val gestureCallbacks by lazy { Handler(HandlerThread("myq-gesture").apply { start() }.looper) }

    private fun tap(x: Int, y: Int): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val builder = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
        hiddenDisplayId()?.let { builder.setDisplayId(it) }
        val gesture = builder.build()
        val latch = CountDownLatch(1)
        var ok = false
        val dispatched = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { ok = true; latch.countDown() }
            override fun onCancelled(g: GestureDescription?) { latch.countDown() }
        }, gestureCallbacks)
        if (!dispatched) return false
        // With no answer the tap may well have landed, so the caller goes on to watch the door.
        return !latch.await(3, TimeUnit.SECONDS) || ok
    }

    // ---- Operations ----

    fun refresh(reason: String) {
        if (hiddenDisplayId() == null) {
            Agent.log("Not checking ($reason): the hidden display is down, and checks never take the real screen")
            return
        }
        worker.execute {
            busy.set(true)
            try {
                // A command is never kept waiting behind a check.
                val (screen, fault) = openSession { Agent.commands.waiting }
                if (!Agent.commands.waiting) report(screen?.let { runner.overlay(it) }, fault)
            } catch (e: Exception) {
                Agent.reportFault("Check failed: ${e.message}")
            } finally {
                busy.set(false)
            }
        }
    }

    /** Queues a command; [Command.answer] completes true once myQ has accepted it (or nothing needed doing). */
    fun execute(cmd: Command, name: String?) {
        worker.execute {
            busy.set(true)
            val previous = service.lastExternalPackage
            val wasInFront = hiddenDisplayId() != null || myqInFront()
            if (hiddenDisplayId() == null) Agent.log("Hidden display is down; using the real screen for this command")
            try {
                runner.run(cmd, name)
            } catch (e: Exception) {
                Agent.log("Command failed: ${e.javaClass.simpleName} ${e.message}")
                Agent.reportFault("Command failed")
            } finally {
                Agent.commands.finish(cmd)
                readScreen()?.takeIf { it.atHome }?.let { report(runner.overlay(it)) }
                if (!wasInFront) returnTo(previous)
                busy.set(false)
            }
        }
    }
}
