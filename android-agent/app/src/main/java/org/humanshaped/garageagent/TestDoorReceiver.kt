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
        when (intent.getStringExtra("door")) {
            "open" -> { Agent.log("adb asked to OPEN"); Agent.setTargetDoorState(0, 0) }
            "close" -> { Agent.log("adb asked to CLOSE"); Agent.setTargetDoorState(0, 1) }
            else -> Agent.setTestDoor(intent.getBooleanExtra("on", true))
        }
    }
}
