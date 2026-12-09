package org.humanshaped.garageagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.app.ActivityOptions
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.CompletableFuture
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
        private const val HOME_TAB_ID = "$MYQ:id/bottom_nav_tab_1"
        private const val OPEN_TIMEOUT_MS = 30_000L
        private const val CLOSE_TIMEOUT_MS = 45_000L
        private const val SETTLE_WAIT_MS = 45_000L
    }

    /** One door on myQ's home screen: its name, status line, and button, read from the same card. */
    data class Card(val name: String?, val status: String?, val button: Rect?, val look: String? = null)

    data class Screen(val cards: List<Card>, val homeTab: Rect?, val texts: List<String>) {
        /** Any door's status: whether myQ is showing doors at all. */
        val status: String? get() = cards.firstOrNull { it.status != null }?.status
        val signature: String get() = cards.joinToString("|") { "${it.name}=${it.status}" }

        /**
         * myQ's home screen: door cards under the bottom tab bar. Other screens reuse the same view
         * ids (Opener Settings labels the serial number "device_status"), so a card alone is not a door.
         */
        val atHome: Boolean get() = homeTab != null && cards.isNotEmpty()

        /** The card for a door by its myQ name; with no name, the only card if there is exactly one. */
        fun card(name: String?): Card? = if (name == null) cards.singleOrNull() else cards.firstOrNull { it.name == name }
    }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "myq-driver") }
    val busy = AtomicBoolean(false)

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

    private fun idOf(n: AccessibilityNodeInfo) = n.viewIdResourceName?.substringAfter(":id/")

    /**
     * A door's name, status, and button sit side by side in one card. Reading them
     * from the same card is what keeps one door's button from being matched to
     * another door's status.
     */
    private fun cardAround(status: AccessibilityNodeInfo): Card {
        val parent = status.parent
        var name: String? = null
        var button: Rect? = null
        val looks = mutableListOf<String>()
        fun look(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 2) return
            val id = idOf(n)
            if (name == null && id == NAME_ID) name = n.text?.toString()?.trim()?.ifEmpty { null }
            if (button == null && (id == BUTTON_ID || n.contentDescription?.toString() == BUTTON_DESC)) button = Rect().also { n.getBoundsInScreen(it) }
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
        var homeTab: Rect? = null
        val texts = mutableListOf<String>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60) return
            val id = idOf(n)
            if (id == STATUS_ID) cards.add(cardAround(n))
            if (homeTab == null && n.viewIdResourceName == HOME_TAB_ID) homeTab = Rect().also { n.getBoundsInScreen(it) }
            n.text?.toString()?.takeIf { it.isNotBlank() && texts.size < 40 }?.let { texts.add(it) }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        return Screen(cards, homeTab, texts)
    }

    /**
     * The structure of myQ's screen as indented lines: view id (without the package),
     * class, content description, whether it is clickable, and short text. For Share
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
            val desc = n.contentDescription?.toString()?.take(40)
            val text = n.text?.toString()?.take(40)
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
        if (!outlineLogged && s?.status != null) {
            outlineLogged = true
            outline().lines().forEach { android.util.Log.d("GarageAgentOutline", it) }
        }
        when {
            fault != null -> Agent.reportFault(fault)
            s == null || s.cards.isEmpty() -> Agent.reportFault("myQ did not show the door")
            else -> Agent.reportCards(s.cards)
        }
    }


    /** Passive reading while myQ happens to be on screen. */
    fun passiveRead() {
        if (busy.get()) return
        worker.execute {
            if (busy.get()) return@execute
            val s = readScreen() ?: return@execute
            if (s.atHome) report(s)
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
    private fun waitForDoor(ms: Long): Screen? {
        val deadline = System.currentTimeMillis() + ms
        var screen: Screen? = null
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(400)
            screen = readScreen()
            if (screen?.atHome == true) return screen
            if (closePopup()) continue
            screen?.homeTab?.let { tap(it.centerX(), it.centerY()) }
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

    private fun restartHiddenDisplay(id: Int): Pair<Screen?, String?> {
        val now = System.currentTimeMillis()
        if (now - lastDisplayRestart < 2 * 60_000L) return null to "The agent cannot see its hidden display"
        lastDisplayRestart = now
        Agent.log("The agent cannot see its hidden display (#$id); making a new one")
        AdbSelf.shell(service, "pkill -f ${DisplayHost::class.java.name}; echo stopped")
        val deadline = System.currentTimeMillis() + 10_000L
        while (hiddenDisplayId() != null && System.currentTimeMillis() < deadline) Thread.sleep(300)
        if (!AdbSelf.startDisplayHost(service)) return null to "Could not restart the hidden display"
        val screen = waitForDoor(30_000L)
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
    private fun openHiddenSession(id: Int): Pair<Screen?, String?> {
        var screen = readScreen()
        if (screen?.atHome == true) return screen to null
        if (!displayTracked(id)) return restartHiddenDisplay(id)
        if (screen == null) launchOnHidden(id)
        screen = waitForDoor(8_000L)
        if (screen?.atHome == true) return screen to null

        repeat(2) {
            if (screen == null) return@repeat
            Agent.log("No door on the hidden display (${seen(screen)}); pressing Back")
            if (!pressBack(id)) return@repeat
            screen = waitForDoor(3_000L)
            if (screen?.atHome == true) { Agent.log("myQ is back on its home screen"); return screen to null }
        }

        if (signedOut(screen)) {
            Agent.log("myQ is signed out (${seen(screen)}); someone has to sign in to myQ on the Pixel")
            return screen to "myQ is signed out on the Pixel"
        }

        Agent.log("No door on the hidden display (${seen(screen)}); starting myQ's screen fresh")
        launchOnHidden(id, fresh = true)
        screen = waitForDoor(20_000L)
        if (screen?.atHome == true) { Agent.log("myQ is back on its home screen"); return screen to null }

        val now = System.currentTimeMillis()
        if (now - lastForceRestart > 5 * 60_000L) {
            lastForceRestart = now
            Agent.log("Still no door (${seen(screen)}); force-stopping and restarting myQ")
            val out = AdbSelf.shell(service, "am force-stop $MYQ && am start --display $id -n $MYQ/${DisplayHost.MYQ_SPLASH} >/dev/null && echo restarted")
            if (out?.contains("restarted") != true) Agent.log("Could not restart myQ through wireless debugging")
            screen = waitForDoor(30_000L)
            if (screen?.atHome == true) { Agent.log("myQ is back after a restart"); return screen to null }
        }
        Agent.log("Hidden display has no myQ door (${seen(screen)})")
        return screen to "myQ did not show the door"
    }

    private fun openSession(): Pair<Screen?, String?> {
        hiddenDisplayId()?.let { return openHiddenSession(it) }
        ensureAwake()?.let { return null to it }
        if (!myqInFront() && !launchMyq()) return null to "myQ is not installed"
        val deadline = System.currentTimeMillis() + 12_000L
        var relaunched = false
        var screen: Screen? = null
        while (System.currentTimeMillis() < deadline) {
            screen = readScreen()
            if (screen?.status != null) break
            if (screen?.homeTab != null) tap(screen.homeTab!!.centerX(), screen.homeTab!!.centerY())
            if (screen == null && !relaunched && System.currentTimeMillis() > deadline - 8_000L) {
                launchMyq(); relaunched = true
            }
            Thread.sleep(400)
        }
        if (screen?.status == null) {
            Agent.log("myQ screen without a door. Visible text: ${screen?.texts?.take(12)}")
            return screen to "myQ did not show the door"
        }
        // myQ redraws from the network shortly after it comes forward; wait for two matching reads.
        Thread.sleep(1500)
        var last = readScreen()
        repeat(4) {
            Thread.sleep(900)
            val next = readScreen()
            if (next?.status != null && next.signature == last?.signature) return next to null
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
        }, null)
        if (!dispatched) return false
        latch.await(3, TimeUnit.SECONDS)
        return ok
    }

    // ---- Operations ----

    fun refresh(reason: String) {
        if (hiddenDisplayId() == null) {
            Agent.log("Not checking ($reason): the hidden display is down, and checks never take the real screen")
            return
        }
        worker.execute {
            busy.set(true)
            val previous = service.lastExternalPackage
            val wasInFront = true
            try {
                val (screen, fault) = openSession()
                report(screen, fault)
            } catch (e: Exception) {
                Agent.reportFault("Check failed: ${e.message}")
            } finally {
                if (!wasInFront) returnTo(previous)
                busy.set(false)
            }
        }
    }

    /** Completes true once myQ has accepted the command (or nothing needed doing), false if it could not. */
    fun command(slot: Int, name: String?, desired: DoorPhase): CompletableFuture<Boolean> {
        val accepted = CompletableFuture<Boolean>()
        worker.execute {
            busy.set(true)
            val previous = service.lastExternalPackage
            val wasInFront = hiddenDisplayId() != null || myqInFront()
            if (hiddenDisplayId() == null) Agent.log("Hidden display is down; using the real screen for this command")
            Agent.commandActive = slot
            try {
                runCommand(slot, name, desired, accepted)
            } catch (e: Exception) {
                Agent.log("Command failed: ${e.javaClass.simpleName} ${e.message}")
                Agent.reportFault("Command failed")
            } finally {
                Agent.commandActive = null
                Agent.inFlight = null
                readScreen()?.takeIf { it.cards.isNotEmpty() }?.let { report(it) }
                accepted.complete(false)
                if (!wasInFront) returnTo(previous)
                busy.set(false)
            }
        }
        return accepted
    }

    /** The door button as it looked before the tap; anything else means myQ is moving the door. */
    @Volatile private var restLook: String? = null

    /** While myQ animates the button but its status line still shows the old state, the door is moving toward [desired]. */
    private fun moving(s: Screen, name: String?, start: DoorPhase, desired: DoorPhase): Screen {
        val c = s.card(name) ?: return s
        if (DoorText.parse(c.status) != start || c.look == restLook) return s
        val text = if (desired == DoorPhase.OPEN) "Opening" else "Closing"
        return s.copy(cards = s.cards.map { if (it === c) it.copy(status = text) else it })
    }

    private fun runCommand(slot: Int, name: String?, desired: DoorPhase, accepted: CompletableFuture<Boolean>) {
        val which = name?.let { " \"$it\"" } ?: ""
        val (first, fault) = openSession()
        if (fault != null) {
            report(first, fault)
            return
        }
        var screen = first!!
        report(screen)
        var card = screen.card(name) ?: run {
            Agent.log(if (name == null) "Not tapping: myQ shows ${screen.cards.size} doors" else "Not tapping: myQ does not show$which")
            return
        }
        var phase = DoorText.parse(card.status)
        if (phase.isMoving) {
            // A door already in motion: accept now, act once it settles.
            accepted.complete(true)
            val until = System.currentTimeMillis() + SETTLE_WAIT_MS
            while (phase.isMoving && System.currentTimeMillis() < until) {
                Thread.sleep(1000)
                screen = readScreen() ?: break
                card = screen.card(name) ?: break
                phase = DoorText.parse(card.status)
                report(screen)
            }
        }
        if (phase == desired) {
            Agent.log("Door$which already ${desired.name.lowercase()}; nothing to do")
            Agent.setTarget(slot, if (desired == DoorPhase.OPEN) 0 else 1)
            accepted.complete(true)
            return
        }
        if (phase != DoorPhase.OPEN && phase != DoorPhase.CLOSED) {
            Agent.log("Not tapping: door$which state is $phase (\"${card.status}\")")
            return
        }
        val start = phase
        var ok = false
        for (attempt in 1..2) {
            // A pop-up can arrive between reading the card and tapping it; look again right before the tap.
            val now = readScreen()?.takeIf { it.atHome } ?: waitForDoor(10_000L)?.takeIf { it.atHome } ?: run {
                Agent.log("Not tapping: something covers myQ's home screen (${seen(readScreen())})")
                return
            }
            val c = now.card(name) ?: run { Agent.log("Not tapping: myQ no longer shows$which"); return }
            if (DoorText.parse(c.status) != start) {
                Agent.log("Not tapping: door$which changed to \"${c.status}\" on its own")
                return
            }
            val button = c.button ?: run {
                Agent.log("Not tapping: the button for$which is not on myQ's card")
                return
            }
            Agent.log("Tapping myQ door button$which to ${if (desired == DoorPhase.OPEN) "open" else "close"}" + if (attempt > 1) " (again, after closing a pop-up)" else "")
            if (!tap(button.centerX(), button.centerY())) {
                Agent.log("Tap gesture was not delivered")
                return
            }
            restLook = c.look
            // myQ answers a tap by animating the button (an arrow) at once; its status line can lag 10 s or more. Home stops waiting at 10 s.
            val acceptDeadline = System.currentTimeMillis() + 8_000L
            var covered = false
            while (System.currentTimeMillis() < acceptDeadline) {
                Thread.sleep(300)
                val s = readScreen()
                if (s != null && !s.atHome) covered = true
                val cc = s?.card(name) ?: continue
                val p = DoorText.parse(cc.status)
                if (cc.button == null || p.isMoving || p == desired || cc.look != restLook) {
                    if (cc.look != restLook && !p.isMoving && p != desired) Agent.log("myQ shows the door moving (button: ${cc.look})")
                    ok = true; break
                }
            }
            if (ok) break
            // Tap again only if a pop-up took the first tap and myQ still shows the door where it started.
            if (attempt == 1 && (covered || readScreen()?.atHome != true) && closePopupNow()) {
                Thread.sleep(1500)
                continue
            }
            break
        }
        if (!ok) {
            Agent.log("myQ did not accept the tap")
            return
        }
        Agent.setTarget(slot, if (desired == DoorPhase.OPEN) 0 else 1)
        accepted.complete(true)
        readScreen()?.let { report(moving(it, name, start, desired)) }

        val timeout = if (desired == DoorPhase.OPEN) OPEN_TIMEOUT_MS else CLOSE_TIMEOUT_MS
        val until = System.currentTimeMillis() + timeout
        var sawClosing = false
        while (System.currentTimeMillis() < until) {
            Thread.sleep(1000)
            val s = readScreen()?.let { moving(it, name, start, desired) } ?: continue
            val c = s.card(name) ?: continue
            val p = DoorText.parse(c.status)
            if (p == DoorPhase.CLOSING) sawClosing = true
            if (p != DoorPhase.UNKNOWN) report(s)
            if (p == desired) {
                Agent.log("Door$which reached ${desired.name.lowercase()}")
                if (desired == DoorPhase.CLOSED) Agent.setObstruction(slot, false)
                return
            }
        }
        val final = readScreen()
        val p = DoorText.parse(final?.card(name)?.status)
        Agent.log("Door$which did not reach ${desired.name.lowercase()} in ${timeout / 1000}s; myQ says \"${final?.card(name)?.status}\"")
        if (desired == DoorPhase.CLOSED && sawClosing && p == DoorPhase.OPEN) Agent.setObstruction(slot, true)
        if (final != null && p != DoorPhase.UNKNOWN) report(final) else Agent.reportFault("Door did not finish moving", slot)
    }
}
