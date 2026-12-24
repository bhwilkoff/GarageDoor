package org.humanshaped.garageagent

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import org.humanshaped.garageagent.hap.Bonjour
import org.humanshaped.garageagent.hap.GarageBackend
import org.humanshaped.garageagent.hap.HapIdentity
import org.humanshaped.garageagent.hap.HapServer
import org.humanshaped.garageagent.hap.HapStatus
import org.humanshaped.garageagent.hap.Iid
import org.humanshaped.garageagent.hap.sha512
import org.humanshaped.garageagent.hap.hex
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The process-wide agent: what we know about each door, the Apple Home
 * accessory that publishes them, and the queue of myQ operations.
 *
 * Doors are matched to Home by their name in myQ, never by their position on
 * myQ's screen, so myQ reordering its list can never make the wrong door move.
 */
object Agent : GarageBackend {
    const val ACCESSORY_NAME = "Garage Door"
    const val HAP_PORT = 51827
    const val TEST_SLOT = 9
    private const val MAX_SLOT = 8
    private const val REFRESH_EVERY_MS = 60_000L
    private const val COMMAND_ACCEPT_WAIT_S = 10L
    const val TEST_DOOR_NAME = "Test Door"

    class Door(val slot: Int, @Volatile var myqName: String?) {
        @Volatile var snapshot = DoorSnapshot(DoorPhase.UNKNOWN, null, 0L, "Not checked yet")
        @Volatile var target: Int? = null
        @Volatile var obstruction = false
        @Volatile var missingSince = 0L
        /** When the agent first saw the state the door is in now. */
        @Volatile var since = 0L
        val isTest get() = slot == TEST_SLOT
        val label get() = if (isTest) "$TEST_DOOR_NAME (pretend)" else myqName ?: "the door"
    }

    private lateinit var appContext: Context
    lateinit var identity: HapIdentity
        private set
    private var server: HapServer? = null
    private var bonjour: Bonjour? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    @Volatile var driver: MyqDriver? = null
    private val doors = ConcurrentSkipListMap<Int, Door>()
    private val gate = CheckGate()
    /** Whether a check of the door is queued or running. */
    val checking get() = gate.pending
    /** myQ is showing its sign-in screen. */
    @Volatile var signedOut = false
    /** Told after a reading changes and on every periodic check. */
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile var lastReadAt = 0L
        private set
    /** Something about myQ's screen that stops the agent from acting, in plain words. */
    @Volatile var screenProblem: String? = null
        private set
    val commands = CommandBoard()
    @Volatile var started = false
        private set

    fun doors(): List<Door> = doors.values.toList()
    fun realDoors(): List<Door> = doors.values.filter { !it.isTest }
    fun door(slot: Int): Door? = doors[slot]
    /** The first door's reading, for the parts of the app that show one door. */
    val snapshot: DoorSnapshot get() = doors[0]?.snapshot ?: DoorSnapshot(DoorPhase.UNKNOWN, null, 0L, "Not checked yet")

    private val logLines = ArrayDeque<String>()
    private lateinit var logFile: File
    private val timeFmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    fun log(msg: String) {
        Log.i("GarageAgent", msg)
        val line = "${timeFmt.format(Date())} ${Redact.oneLine(msg)}"
        synchronized(logLines) {
            logLines.addLast(line)
            while (logLines.size > 200) logLines.removeFirst()
            if (::logFile.isInitialized) {
                if (logFile.length() > 512_000) logFile.renameTo(File(logFile.parentFile, "agent.log.1"))
                logFile.appendText(line + "\n")
            }
        }
    }

    fun recentLog(n: Int): List<String> = synchronized(logLines) { logLines.toList().takeLast(n) }

    // ---- Doors, remembered by name ----

    private fun prefs() = appContext.getSharedPreferences("agent", Context.MODE_PRIVATE)

    private fun loadDoors() {
        val saved = prefs().getString("doors", null)
        if (saved != null) {
            val o = JSONObject(saved)
            for (k in o.keys()) {
                val slot = k.toIntOrNull() ?: continue
                doors[slot] = Door(slot, o.optString(k).ifEmpty { null })
            }
        }
        if (doors[0] == null) doors[0] = Door(0, null)
        if (prefs().getBoolean("testDoor", false)) addTestDoor()
    }

    private fun saveDoors() {
        val o = JSONObject()
        for (d in realDoors()) o.put(d.slot.toString(), d.myqName ?: "")
        prefs().edit().putString("doors", o.toString()).apply()
    }

    private fun dbHash(srv: HapServer) = sha512(srv.accessoryDatabase(includeValues = false).toString().toByteArray()).hex().take(16)

    /** The set of doors changed: tell Home to read the accessory again. */
    private fun onDoorsChanged() {
        val srv = server ?: return
        val hash = dbHash(srv)
        if (hash == identity.dbHash) return
        identity.configNumber++
        identity.dbHash = hash
        identity.save()
        bonjour?.advertise(ACCESSORY_NAME, HAP_PORT, identity)
        log("Apple Home will now see ${realDoors().size} door${if (realDoors().size == 1) "" else "s"}${if (doors[TEST_SLOT] != null) " plus the test door" else ""}")
    }

    /** Removes a door myQ no longer shows. The first door is never removed. */
    fun forgetDoor(slot: Int) {
        if (slot == 0 || slot == TEST_SLOT) return
        val d = doors.remove(slot) ?: return
        prefs().edit().remove("label.$slot").apply()
        saveDoors()
        log("Removed \"${d.myqName}\" from Apple Home")
        onDoorsChanged()
    }

    /** A door that vanished just as a new one appeared, which is what a rename in myQ looks like. */
    fun renameOffer(): Pair<Door, Door>? = realDoors().firstNotNullOfOrNull { new ->
        val old = doors[prefs().getInt("renameFrom.${new.slot}", -1)]
        if (old != null && old.missingSince > 0 && new.missingSince == 0L) old to new else null
    }

    /** The owner says the new door is not the old one; the old one can then be removed. */
    fun rejectRename() {
        val (_, new) = renameOffer() ?: return
        prefs().edit().remove("renameFrom.${new.slot}").apply()
        log("\"${new.myqName}\" is a different door")
    }

    /** A door myQ has not shown for ten minutes. */
    fun removableDoor(): Door? = realDoors().firstOrNull {
        it.slot != 0 && it.missingSince > 0 && System.currentTimeMillis() - it.missingSince > 10 * 60_000L
    }

    /** The owner says it is the same door: the old Home tile takes the new name, and the new one goes. */
    fun acceptRename() {
        val (old, new) = renameOffer() ?: return
        doors.remove(new.slot)
        old.myqName = new.myqName
        old.missingSince = 0L
        prefs().edit().remove("renameFrom.${new.slot}").remove("label.${new.slot}").apply()
        saveDoors()
        log("\"${old.myqName}\" keeps its place in Apple Home under its new name")
        onDoorsChanged()
        requestRefresh("renamed door")
    }

    // ---- The pretend door, for seeing two doors in Home without a second door ----

    private fun addTestDoor() {
        doors[TEST_SLOT] = Door(TEST_SLOT, TEST_DOOR_NAME).also {
            it.snapshot = DoorSnapshot(DoorPhase.CLOSED, "Closed", System.currentTimeMillis(), null)
            it.target = 1
        }
    }

    fun setTestDoor(on: Boolean) {
        if (on == (doors[TEST_SLOT] != null)) return
        prefs().edit().putBoolean("testDoor", on).apply()
        if (on) addTestDoor() else doors.remove(TEST_SLOT)
        log(if (on) "Test door added: it opens and closes in pretend only" else "Test door removed")
        onDoorsChanged()
    }

    private fun simulateTestDoor(d: Door, target: Int) {
        val moving = if (target == 0) DoorPhase.OPENING else DoorPhase.CLOSING
        val done = if (target == 0) DoorPhase.OPEN else DoorPhase.CLOSED
        if (d.snapshot.phase == done) { d.target = target; return }
        d.target = target
        reportDoor(d, DoorSnapshot(moving, moving.name.lowercase(), System.currentTimeMillis(), null))
        scheduler.schedule({ reportDoor(d, DoorSnapshot(done, done.name.lowercase(), System.currentTimeMillis(), null)) }, 6, TimeUnit.SECONDS)
    }

    // ---- Life cycle ----

    @Synchronized
    fun start(context: Context) {
        if (started) return
        appContext = context.applicationContext
        logFile = File(appContext.filesDir, "agent.log")
        identity = HapIdentity.load(appContext)
        if (identity.replacedUnreadable) {
            prefs().edit().putBoolean("pairingLost", true).apply()
            log("The saved Apple Home pairing could not be read; starting over. Remove the old door in Home and add it again.")
        }
        AdbSelf.importProvisionedKey(appContext)
        loadDoors()
        val version = appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "1.0"
        val srv = HapServer(identity, this, ACCESSORY_NAME, version, HAP_PORT, ::log) { onPairingChanged() }
        val hash = dbHash(srv)
        if (identity.dbHash != hash) {
            if (identity.dbHash.isNotEmpty()) identity.configNumber++
            identity.dbHash = hash
            identity.save()
        }
        server = srv
        // Home devices that connect before the first reading see a door with no state and may never
        // subscribe to it; let them in once there is a reading, or after a minute regardless.
        scheduler.schedule({ startServing("no reading after 60 s") }, 60, TimeUnit.SECONDS)
        val wm = appContext.getSystemService(WifiManager::class.java)
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "garage-agent").apply { acquire() }
        scheduler.scheduleWithFixedDelay({ runCatching { periodicCheck() }.onFailure { log("Periodic check failed: ${it.message}") } }, 15, 15, TimeUnit.SECONDS)
        started = true
        scheduler.execute { runCatching { AdbSelf.confirmExistingPairing(appContext) } }
        log("Agent started (paired=${identity.isPaired}, setup code ${identity.setupCode})")
    }

    @Volatile private var serving = false
    private var serveFailures = 0
    private var nextServeAt = 0L

    /** Opens the accessory to Apple Home. A failure is retried with a growing pause, up to 30 minutes. */
    @Synchronized
    private fun startServing(why: String) {
        if (serving || System.currentTimeMillis() < nextServeAt) return
        val srv = server ?: return
        try {
            srv.start()
            // Reused after a pairing reset: a second one would leave the first advertising beside it.
            val b = bonjour ?: Bonjour(appContext, ::log).also { bonjour = it }
            b.advertise(ACCESSORY_NAME, HAP_PORT, identity)
            serving = true
            serveFailures = 0
            log("Apple Home can connect now ($why)")
        } catch (e: Exception) {
            srv.stop()
            val pause = minOf(30 * 60_000L, 15_000L shl minOf(serveFailures++, 7))
            nextServeAt = System.currentTimeMillis() + pause
            log("Apple Home cannot connect yet (${e.javaClass.simpleName} ${e.message}); trying again in ${pause / 1000}s")
        }
    }

    @Volatile private var lastDrop = 0L

    private fun onPairingChanged() {
        if (identity.isPaired) prefs().edit().remove("pairingLost").apply()
        bonjour?.advertise(ACCESSORY_NAME, HAP_PORT, identity)
    }

    fun resetPairing() {
        identity.clearPairings()
        // Before the first start there is nothing to restart, and binding early would block that start.
        synchronized(this) {
            if (serving) {
                server?.stop()
                serving = false
                startServing("pairing reset")
            }
        }
        onPairingChanged()
        log("Apple Home pairing reset")
    }

    fun controllerSessions(): Int = server?.connectionCount() ?: 0

    private var driverMissingSince = 0L

    /** A crashed accessibility service stays unbound until re-enabled; re-enable it ourselves. */
    private fun healAccessibility() {
        if (driver != null) { driverMissingSince = 0L; return }
        val now = System.currentTimeMillis()
        if (driverMissingSince == 0L) { driverMissingSince = now; return }
        if (now - driverMissingSince < 20_000L) return
        val cr = appContext.contentResolver
        val key = android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        val me = "${appContext.packageName}/${AgentService::class.java.name}"
        val current = android.provider.Settings.Secure.getString(cr, key).orEmpty()
        val wanted = prefs().getBoolean("a11yWanted", false)
        if (me !in current && !wanted) return
        try {
            val others = current.split(":").filter { it.isNotBlank() && it != me }
            android.provider.Settings.Secure.putString(cr, key, others.joinToString(":"))
            Thread.sleep(800)
            android.provider.Settings.Secure.putString(cr, key, (others + me).joinToString(":"))
            log(if (me in current) "Re-enabled the accessibility service (it was enabled but not bound)" else "Re-added the accessibility service after it was removed (force-stop?)")
            driverMissingSince = now
        } catch (e: SecurityException) {
            log("Accessibility service is unbound and the agent lacks WRITE_SECURE_SETTINGS to fix it")
            driverMissingSince = now + 10 * 60_000L
        }
    }

    private var hostMissingSince = 0L
    private var nextHostAttempt = 0L
    private var hostFailures = 0

    /** Keeps the hidden display alive: if it is gone, restart DisplayHost through local adb. */
    private fun healDisplayHost() {
        val d = driver ?: return
        val now = System.currentTimeMillis()
        if (d.hiddenDisplayId() != null) { hostMissingSince = 0L; hostFailures = 0; return }
        if (hostMissingSince == 0L) { hostMissingSince = now; return }
        if (now - hostMissingSince < 20_000L || now < nextHostAttempt) return
        log("Hidden display is missing; restarting it")
        if (AdbSelf.startDisplayHost(appContext)) {
            hostFailures = 0
            nextHostAttempt = now + 60_000L
        } else {
            hostFailures++
            nextHostAttempt = now + minOf(30 * 60_000L, 60_000L shl minOf(hostFailures, 5))
        }
    }

    /** After pairing or granting: retry the hidden display now instead of waiting out the backoff. */
    fun healNow() {
        hostFailures = 0; nextHostAttempt = 0L
        hostMissingSince = System.currentTimeMillis() - 20_000L
        driverMissingSince = if (driver == null) System.currentTimeMillis() - 20_000L else 0L
        scheduler.execute { runCatching { periodicCheck() } }
    }

    private var serviceGoneSince = 0L

    private fun changed() {
        scheduler.execute { runCatching { onChange?.invoke() } }
    }

    private fun periodicCheck() {
        changed()
        healAccessibility()
        healDisplayHost()
        val now = System.currentTimeMillis()
        serviceGoneSince = if (driver != null) 0L else if (serviceGoneSince == 0L) now else serviceGoneSince
        // With no way to check the door, an old "closed" must not keep being served to Home.
        // A command still reads the door on the real screen, and that reading stands for the same while.
        blindFault(now, serviceGoneSince, hostMissingSince, lastReadAt)?.let { reportFault(it) }
        if (serveFailures > 0) startServing("retry")
        doors[TEST_SLOT]?.let { it.snapshot = it.snapshot.copy(seenAt = System.currentTimeMillis()) }
        if (driver == null) return
        if (System.currentTimeMillis() - lastReadAt > REFRESH_EVERY_MS) requestRefresh("scheduled")
    }

    fun requestRefresh(reason: String) = check(reason, asked = false)

    /** The person tapped Check now. */
    fun checkNow() = check("checked from the agent screen", asked = true)

    private fun check(reason: String, asked: Boolean) {
        if (!gate.request(System.currentTimeMillis(), asked)) return
        val d = driver
        if (d == null) {
            gate.done()
            reportFault("Accessibility service is off")
            return
        }
        d.refresh(reason) { gate.done(); changed() }
    }

    // ---- Readings from myQ ----

    /** A reading that could not see the doors at all: every real door gets the fault. */
    fun reportFault(fault: String, slot: Int? = null) {
        for (d in realDoors()) if (slot == null || d.slot == slot) reportDoor(d, DoorSnapshot(DoorPhase.UNKNOWN, null, d.snapshot.seenAt, fault))
    }

    /** One reading of myQ's screen: every door card it showed. */
    fun reportCards(cards: List<Card>) {
        val now = System.currentTimeMillis()
        lastReadAt = now
        signedOut = false
        screenProblem = problemWith(cards)
        val dupes = duplicateNames(cards)
        val known = realDoors()
        val plan = matchDoors(known.associate { it.slot to it.myqName }, cards, prefs().getInt("nextSlot", 1), MAX_SLOT)
        plan.ignored.forEach { log("myQ shows more doors than Garage Agent supports; ignoring \"$it\"") }
        for ((slot, name) in plan.created) {
            doors[slot] = Door(slot, name)
            log("myQ shows a new door, \"$name\"; adding it to Apple Home")
        }
        prefs().edit().putInt("nextSlot", plan.nextSlot).apply()
        plan.renameOffer?.let { (old, new) -> prefs().edit().putInt("renameFrom.$new", old).apply() }
        for ((slot, name) in plan.names) doors[slot]?.myqName = name
        val seen = mutableSetOf<Int>()
        for ((slot, card) in plan.seen) {
            val door = doors[slot] ?: continue
            seen.add(slot)
            door.missingSince = 0L
            val phase = DoorText.parse(card.status)
            reportDoor(door, DoorSnapshot(phase, card.status, now, if (phase == DoorPhase.UNKNOWN) "Unrecognized myQ status" else null))
        }
        // Both doors on screen at once are two doors, so the rename question is settled for good.
        seen.filter { prefs().getInt("renameFrom.$it", -1) in seen }.forEach { prefs().edit().remove("renameFrom.$it").apply() }
        for (d in realDoors()) {
            if (d.slot in seen) continue
            if (d.missingSince == 0L) d.missingSince = now
            val why = if (d.myqName != null && d.myqName in dupes) "Two doors share this name in myQ" else "myQ does not show this door right now"
            reportDoor(d, DoorSnapshot(DoorPhase.UNKNOWN, null, d.snapshot.seenAt, why))
        }
        if (plan.created.isNotEmpty() || plan.names.isNotEmpty()) { saveDoors(); onDoorsChanged() }
        startServing("first door reading")
    }

    private fun reportDoor(d: Door, s: DoorSnapshot) {
        val old = d.snapshot
        val merged = keepLastKnown(old, s)
        d.snapshot = merged
        if (merged.phase != DoorPhase.UNKNOWN && (merged.phase != old.phase || d.since == 0L)) d.since = merged.seenAt
        val name = if (realDoors().size > 1 || d.isTest) " \"${d.label}\"" else "" // quoted, so Share report can mask a name it no longer knows
        if (merged.phase != old.phase || merged.fault != old.fault) {
            log("Door$name: ${merged.phase}${merged.rawText?.let { " (\"$it\")" } ?: ""}${merged.fault?.let { " fault: $it" } ?: ""}")
            changed()
        }
        val newTarget = if (commands.holds(d.slot) != null) d.target else when (merged.phase) {
            DoorPhase.OPEN, DoorPhase.OPENING -> 0
            DoorPhase.CLOSED, DoorPhase.CLOSING -> 1
            else -> d.target
        }
        // Closed is closed however it got there, so an old obstruction warning no longer applies.
        if (merged.fault == null && merged.phase == DoorPhase.CLOSED) setObstruction(d.slot, false)
        val srv = server ?: return
        if (newTarget != null && newTarget != d.target) {
            d.target = newTarget
            srv.notifyChanged(Iid.door(d.slot, Iid.TARGET_DOOR), newTarget)
        } else if (d.isTest && newTarget != null) {
            srv.notifyChanged(Iid.door(d.slot, Iid.TARGET_DOOR), newTarget)
        }
        val cur = currentDoorState(d.slot)
        if (cur != null && (merged.phase != old.phase || old.fault != null)) srv.notifyChanged(Iid.door(d.slot, Iid.CURRENT_DOOR), cur)
        val wasUnknown = old.fault != null || System.currentTimeMillis() - old.seenAt > STALE_MS
        if (cur != null && wasUnknown && !d.isTest && System.currentTimeMillis() - lastDrop > 10 * 60_000L) {
            lastDrop = System.currentTimeMillis()
            val n = srv.dropUnsubscribed()
            if (n > 0) log("Door is readable again; asked $n Home device${if (n == 1) "" else "s"} not listening for updates to reconnect")
        }
    }

    fun setObstruction(slot: Int, on: Boolean) {
        val d = doors[slot] ?: return
        if (d.obstruction == on) return
        d.obstruction = on
        log("Obstruction${if (realDoors().size > 1) " \"${d.label}\"" else ""}: $on")
        server?.notifyChanged(Iid.door(slot, Iid.OBSTRUCTION), on)
    }

    fun setTarget(slot: Int, t: Int) {
        val d = doors[slot] ?: return
        if (d.target == t) return
        d.target = t
        server?.notifyChanged(Iid.door(slot, Iid.TARGET_DOOR), t)
    }

    // ---- GarageBackend ----

    override fun doorSlots(): List<Int> = doors.keys.toList()

    override fun doorName(slot: Int): String = when {
        slot == TEST_SLOT -> TEST_DOOR_NAME
        else -> doors[slot]?.myqName ?: "Garage Door ${slot + 1}"
    }

    override fun doorLabel(slot: Int): String {
        prefs().getString("label.$slot", null)?.let { return it }
        return if (slot == 0) ACCESSORY_NAME else doorName(slot)
    }

    override fun setDoorLabel(slot: Int, label: String) {
        prefs().edit().putString("label.$slot", label).apply()
        log("Apple Home renamed \"${doors[slot]?.label ?: "a door"}\" to \"$label\"")
    }

    override fun currentDoorState(slot: Int): Int? {
        val d = doors[slot] ?: return null
        val s = d.snapshot
        val age = System.currentTimeMillis() - s.seenAt
        if (!d.isTest && age > 2 * 60_000L) scheduler.execute { requestRefresh("Home asked, reading is ${age / 60_000} min old") }
        if (s.fault != null || age > STALE_MS) return null
        return s.phase.hap
    }

    override fun targetDoorState(slot: Int): Int {
        val d = doors[slot] ?: return 1
        return d.target ?: when (d.snapshot.phase) {
            DoorPhase.OPEN, DoorPhase.OPENING -> 0
            else -> 1
        }
    }

    override fun obstructionDetected(slot: Int): Boolean = doors[slot]?.obstruction ?: false

    override fun setTargetDoorState(slot: Int, target: Int): Int {
        val d = doors[slot] ?: return HapStatus.NOT_FOUND
        if (d.isTest) { simulateTestDoor(d, target); return HapStatus.SUCCESS }
        val drv = driver ?: run {
            log("Command refused: accessibility service is off")
            return HapStatus.COMMUNICATION_FAILURE
        }
        screenProblem?.let { log("Command refused: $it"); return HapStatus.COMMUNICATION_FAILURE }
        val desired = if (target == 0) DoorPhase.OPEN else DoorPhase.CLOSED
        val (cmd, new) = commands.submit(slot, desired)
        val name = d.myqName.takeIf { realDoors().size > 1 }
        if (new) drv.execute(cmd, name) else log("Repeat $desired while one is running")
        val accepted = try {
            cmd.answer.get(COMMAND_ACCEPT_WAIT_S, TimeUnit.SECONDS)
        } catch (e: Exception) {
            log("Command $desired not accepted in time: ${e.javaClass.simpleName}")
            cmd.abandon()
        }
        if (!accepted) return HapStatus.COMMUNICATION_FAILURE
        setTarget(slot, target)
        return HapStatus.SUCCESS
    }

    override fun identify() = log("Identify requested by Apple Home")
}
