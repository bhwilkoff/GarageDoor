package org.humanshaped.garageagent

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import java.util.concurrent.Executors

/** The shell jobs started from the checklist, kept here so they survive a rotation. */
object Setup {
    @Volatile var busy: Job? = null
        private set
    @Volatile var grantFailed = false
    @Volatile var startFailed = false
        private set
    private val worker = Executors.newSingleThreadExecutor()

    @Synchronized
    fun grant(context: Context) {
        if (busy != null) return
        busy = Job.PERMISSIONS
        val app = context.applicationContext
        worker.execute {
            try {
                grantFailed = runCatching { AdbSelf.grantAll(app).isNotEmpty() }.getOrDefault(true)
                if (!grantFailed) { PairingFlow.settle(); Agent.healNow() }
            } finally {
                busy = null
            }
        }
    }

    @Synchronized
    fun startDisplay(context: Context) {
        if (busy != null) return
        busy = Job.DISPLAY
        startFailed = false
        val app = context.applicationContext
        worker.execute {
            try {
                startFailed = !runCatching { AdbSelf.startDisplayHost(app) }.getOrDefault(false)
            } finally {
                busy = null
            }
        }
    }
}

fun missingPermissions(context: Context): List<String> = buildList {
    if (context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) add(SECURE_SETTINGS)
    val services = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
    if (!services.contains("${context.packageName}/${AgentService::class.java.name}")) add(ACCESSIBILITY)
    if (!context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)) add(BATTERY)
}

/** The phone's and the agent's current state, for the checklist and the notification. */
fun readInputs(context: Context): Inputs {
    val prefs = context.getSharedPreferences("agent", Context.MODE_PRIVATE)
    val now = System.currentTimeMillis()
    val missing = missingPermissions(context)
    val hidden = Agent.driver?.hiddenDisplayId() != null
    val real = Agent.realDoors()
    val hasKey = AdbSelf.hasKey()
    val id = Agent.identity
    return Inputs(
        now = now,
        myqVersion = runCatching { context.packageManager.getPackageInfo(MyqDriver.MYQ, 0).versionName }.getOrNull(),
        signedOut = Agent.signedOut,
        autoUpdateAnswered = prefs.getBoolean("autoUpdateAnswered", false),
        devOptionsOn = Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1,
        wirelessDebuggingOn = AdbSelf.wirelessDebuggingOn(context),
        notificationsAllowed = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled(),
        hasKey = hasKey,
        // The hidden screen is only ever started through the agent's own pairing.
        pairingConfirmed = AdbSelf.pairingConfirmed() || (hasKey && hidden),
        shellOk = AdbSelf.lastShellOk,
        pairing = PairingFlow.step,
        pairingMessage = PairingFlow.message,
        secureSettings = SECURE_SETTINGS !in missing,
        accessibilityOn = ACCESSIBILITY !in missing,
        batteryExempt = BATTERY !in missing,
        driverRunning = Agent.driver != null,
        hiddenDisplay = hidden,
        busy = Setup.busy,
        grantFailed = Setup.grantFailed,
        startFailed = Setup.startFailed,
        doors = Agent.doors().map { DoorInput(it.slot, it.label, it.snapshot, it.isTest) },
        screenProblem = Agent.screenProblem,
        rename = Agent.renameOffer()?.let { (old, new) -> old.label to new.label },
        removable = Agent.removableDoor()?.label,
        checking = Agent.checking,
        homeDevices = id.pairings.size,
        pairingLost = prefs.getBoolean("pairingLost", false),
        setupCode = id.setupCode,
    )
}
