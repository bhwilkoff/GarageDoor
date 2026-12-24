package org.humanshaped.garageagent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Turns the pretend second door on or off, so two doors can be tried in Apple
 * Home without a second myQ door. Only the shell can send it (it requires the
 * DUMP permission), so it is reachable from a computer over adb and nothing else:
 *
 *   adb shell am broadcast -n org.humanshaped.garageagent/.TestDoorReceiver --ez on true
 *
 * MOVES THE REAL DOOR: `--es door open` or `--es door close` sends the first door the
 * same command Apple Home sends, to try the command path from a computer.
 */
class TestDoorReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Agent.start(context)
        val target = when (intent.getStringExtra("door")) {
            "open" -> 0
            "close" -> 1
            else -> return Agent.setTestDoor(intent.getBooleanExtra("on", true))
        }
        // The command waits for myQ to answer, so it must not sit on the main thread.
        val pending = goAsync()
        Thread {
            try {
                Agent.log("adb asked to ${if (target == 0) "OPEN" else "CLOSE"}")
                Agent.setTargetDoorState(0, target)
            } finally {
                pending.finish()
            }
        }.start()
    }
}
