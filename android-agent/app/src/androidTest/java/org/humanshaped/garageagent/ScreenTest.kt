package org.humanshaped.garageagent

import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.humanshaped.garageagent.hap.Pairing
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The setup screen on a real Android, with states the test phone cannot reach put in by hand.
 * It clears the Apple Home pairing, so never run it on the phone that runs the door.
 */
@RunWith(AndroidJUnit4::class)
class ScreenTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val now = System.currentTimeMillis()
    private val working = Inputs(now = now, doors = listOf(DoorInput(0, "Garage", DoorSnapshot(DoorPhase.CLOSED, "Closed", now))))
    private val unpaired = Inputs(
        now = now, hasKey = false, pairingConfirmed = false, shellOk = null, secureSettings = false, accessibilityOn = false,
        batteryExempt = false, driverRunning = false, hiddenDisplay = false, homeDevices = 0,
        doors = listOf(DoorInput(0, "the door", DoorSnapshot(DoorPhase.UNKNOWN, null, 0L, NOT_CHECKED))),
    )

    @After fun tearDown() {
        MainActivity.inputsForTest = null
        PairingFlow.cancel(instrumentation.targetContext)
    }

    private fun screen(inputs: Inputs?, body: (ActivityScenario<MainActivity>) -> Unit) {
        MainActivity.inputsForTest = inputs?.let { i -> { i } }
        ActivityScenario.launch(MainActivity::class.java).use {
            instrumentation.waitForIdleSync()
            body(it)
        }
    }

    private fun <T> ActivityScenario<MainActivity>.read(f: (MainActivity) -> T): T {
        var out: T? = null
        onActivity { out = f(it) }
        @Suppress("UNCHECKED_CAST")
        return out as T
    }

    private fun all(v: View): List<View> =
        listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    private fun views(a: MainActivity) = all(a.findViewById(android.R.id.content))
    private fun headings(a: MainActivity) = views(a).filter { it.isAccessibilityHeading }

    private fun ActivityScenario<MainActivity>.tap(label: String) {
        onActivity { a -> views(a).filterIsInstance<Button>().first { it.text.toString() == label && it.isShown }.performClick() }
        instrumentation.waitForIdleSync()
    }

    private fun ActivityScenario<MainActivity>.answer(which: Int) {
        onActivity { it.dialog!!.getButton(which).performClick() }
        instrumentation.waitForIdleSync()
    }

    private fun ActivityScenario<MainActivity>.intents(): MutableList<Intent> {
        val seen = mutableListOf<Intent>()
        onActivity { a -> a.launcher = { seen.add(it) } }
        return seen
    }

    private fun shot(name: String) {
        Thread.sleep(700)
        val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "screens").apply { mkdirs() }
        val picture = instrumentation.uiAutomation.takeScreenshot()
        File(dir, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun ActivityScenario<MainActivity>.bottom() {
        onActivity { a -> views(a).filterIsInstance<ScrollView>().first().fullScroll(View.FOCUS_DOWN) }
        instrumentation.waitForIdleSync()
    }

    @Test fun finishedRowsAreOneLineUntilTapped() = screen(working) { s ->
        val why = "The agent works the official myQ app"
        fun shown() = s.read { a -> views(a).filterIsInstance<TextView>().count { it.text.startsWith(why) && it.isShown } }
        assertEquals(0, shown())
        shot("after-working")
        s.onActivity { headings(it)[0].performClick() }
        instrumentation.waitForIdleSync()
        assertEquals(1, shown())
        s.recreate()
        instrumentation.waitForIdleSync()
        assertEquals("stays open across rotation", 1, shown())
    }

    @Test fun eachStepIsOneHeadingThatSaysItsStatusAndNothingRepeats() = screen(working) { s ->
        val descriptions = s.read { a -> headings(a).map { it.contentDescription.toString() } }
        assertEquals(7, descriptions.size)
        assertTrue(descriptions.toString(), descriptions.all { it.endsWith(", done") })
        var changes = 0
        s.onActivity { a ->
            views(a).filterIsInstance<TextView>().forEach {
                it.addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(e: Editable?) { changes++ }
                    override fun beforeTextChanged(c: CharSequence?, x: Int, y: Int, z: Int) {}
                    override fun onTextChanged(c: CharSequence?, x: Int, y: Int, z: Int) {}
                })
            }
            repeat(3) { a.render() }
        }
        assertEquals(0, changes)
    }

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }

    // MEASURES (design): the clock and the phone's own buttons can be read over this screen, in the light theme and the dark one
    // IF RED (2): hold the merge; they would be white on white, or black on black
    // SEEN RED: android-agent/app/src/main/java/org/humanshaped/garageagent/MainActivity.kt: `if (night) 0 else dark` -> `dark`
    @Test fun theClockCanBeReadInEitherTheme() {
        val dark = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        try {
            for (night in listOf(true, false)) {
                shell("cmd uimode night ${if (night) "yes" else "no"}")
                screen(working) { s ->
                    val (isNight, icons) = s.read { a ->
                        (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) to
                            a.window.insetsController!!.systemBarsAppearance
                    }
                    assertEquals("the phone changed theme", night, isNight)
                    assertEquals(if (night) 0 else dark, icons and dark)
                    if (night) shot("after-working-dark")
                }
            }
        } finally {
            shell("cmd uimode night no")
        }
    }

    @Test fun pairingExplainsItselfBeforeLeaving() = screen(unpaired) { s ->
        val seen = s.intents()
        shot("after-setup")
        s.tap("Pair")
        assertTrue(s.read { it.dialog!!.isShowing })
        assertTrue(seen.isEmpty())
        shot("after-pair-dialog")
        s.answer(AlertDialog.BUTTON_POSITIVE)
        assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, seen.single().action)
    }

    @Test fun otherStatesForTheRecord() {
        screen(working.copy(signedOut = true)) { shot("after-signed-out") }
        screen(working.copy(rename = "Bay 1" to "Bay 2", removable = "Bay 1", autoUpdateAnswered = false)) { s ->
            shot("after-rename")
            s.bottom()
            shot("after-rename-bottom")
        }
        screen(working.copy(homeDevices = 0)) { shot("after-setup-code") }
    }

    @Test fun disconnectingAppleHomeAsksFirst() {
        Agent.identity.upsert(Pairing("screen-test", ByteArray(32), true))
        screen(null) { s ->
            fun paired() = Agent.identity.pairings.size
            s.onActivity { headings(it)[6].performClick() }
            instrumentation.waitForIdleSync()
            s.bottom()
            s.tap("Disconnect Apple Home")
            assertTrue(s.read { it.dialog!!.isShowing })
            assertEquals(1, paired())
            shot("after-disconnect-dialog")
            s.answer(AlertDialog.BUTTON_POSITIVE)
            assertEquals(0, paired())
        }
    }

    @Test fun getHelpCopiesTheReportAndOpensTheIssuePage() = screen(working) { s ->
        val seen = s.intents()
        s.onActivity { it.getHelp() }
        instrumentation.waitForIdleSync()
        shot("after-get-help")
        s.answer(AlertDialog.BUTTON_POSITIVE)
        assertEquals(Intent.ACTION_VIEW, seen.single().action)
        // Android hands the clipboard only to the app in focus, which returns a moment after the dialog closes.
        var copied: String? = null
        for (i in 1..50) {
            copied = s.read { it.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() }
            if (copied != null) break
            Thread.sleep(200)
        }
        assertTrue("$copied", copied.orEmpty().startsWith("Garage Agent report"))
        assertEquals(MainActivity.ISSUE_URL, seen.single().dataString)
    }
}
