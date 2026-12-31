package org.humanshaped.garageagent

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Opens the setup screen as a new person's phone shows it: myQ is on it, and the agent still has to be paired. All made up. */
class ShotsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MainActivity.inputsForTest = {
            Inputs(
                now = System.currentTimeMillis(), hasKey = false, pairingConfirmed = false, shellOk = null, secureSettings = false,
                accessibilityOn = false, batteryExempt = false, driverRunning = false, hiddenDisplay = false, homeDevices = 0,
                doors = listOf(DoorInput(0, "Garage", DoorSnapshot(DoorPhase.UNKNOWN, null, 0L, NOT_CHECKED))),
            )
        }
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
