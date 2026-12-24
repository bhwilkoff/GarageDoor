package org.humanshaped.garageagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the setup screen and the notification tell the owner, from states a phone can be in. */
class ChecklistTest {
    private val now = 100 * 60 * 60_000L
    private val good = Inputs(
        now = now,
        doors = listOf(DoorInput(0, "Garage", DoorSnapshot(DoorPhase.CLOSED, "Closed", now))),
    )
    private val fresh = Inputs(
        now = now, hasKey = false, pairingConfirmed = false, shellOk = null, wirelessDebuggingOn = false, notificationsAllowed = true,
        secureSettings = false, accessibilityOn = false, batteryExempt = false, driverRunning = false, hiddenDisplay = false, homeDevices = 0,
        doors = listOf(DoorInput(0, "the door", DoorSnapshot(DoorPhase.UNKNOWN, null, 0L, NOT_CHECKED))),
    )

    private fun Inputs.step(n: Int) = buildChecklist(this).steps[n - 1]
    private fun Step.acts() = actions.map { it.act }

    @Test fun aKeyFileAloneIsNotAPairing() {
        for (at in listOf(PairingFlow.Step.FAILED, PairingFlow.Step.IDLE)) {
            val s = fresh.copy(hasKey = true, pairing = at, pairingMessage = "Pairing failed.").step(3)
            assertEquals(Status.NeedsYou, s.status)
            assertEquals(listOf(Act.PAIR), s.acts())
        }
    }

    @Test fun removingADoorAndRenamingNeverReplaceCheckNow() {
        val s = good.copy(rename = "Bay 1" to "Bay 2", removable = "Bay 1").step(6)
        assertEquals(listOf(Act.CHECK_NOW, Act.SAME_DOOR, Act.DIFFERENT_DOOR, Act.REMOVE_DOOR), s.acts())
        assertEquals("Is Bay 2 the old Bay 1?", s.question)
    }

    @Test fun signedOutIsTheFirstThingToDo() {
        val i = good.copy(signedOut = true)
        val model = buildChecklist(i)
        assertEquals(1, model.next!!.number)
        assertEquals(listOf(Act.SIGN_IN), model.next!!.acts())
        assertEquals(Status.Waiting(1), i.step(6).status)
    }

    @Test fun aStepNobodyCanActOnIsWaitingAndNotCounted() {
        val model = buildChecklist(fresh)
        assertEquals(listOf(Status.Waiting(3), Status.Waiting(3), Status.Waiting(3)), model.steps.subList(3, 6).map { it.status })
        assertEquals("steps 2 and 3", 2, model.toFix)
    }

    @Test fun aDoneRowNeverAsksForAnythingOrShowsAFailure() {
        val bad = listOf("Open Developer options", "First turn on", "failed", "could not", "Pair again", "Missing", "Tap ")
        val flags = listOf(true, false)
        for (confirmed in flags) for (wireless in flags) for (dev in flags) for (secure in flags) for (shell in listOf(true, false, null))
            for (pairing in PairingFlow.Step.values()) for (hidden in flags) {
                val i = good.copy(
                    pairingConfirmed = confirmed, wirelessDebuggingOn = wireless, devOptionsOn = dev, secureSettings = secure,
                    shellOk = shell, pairing = pairing, pairingMessage = "Pairing failed. Tap Grant.", hiddenDisplay = hidden,
                )
                for (s in buildChecklist(i).steps.filter { it.status == Status.Done }) {
                    assertTrue("${s.title}: ${s.detail} in $i", bad.none { s.detail.contains(it) })
                }
            }
    }

    @Test fun theTopHasTheFirstRowsOwnButton() {
        val model = buildChecklist(fresh.copy(wirelessDebuggingOn = true))
        assertEquals(model.steps.first { it.status == Status.NeedsYou }, model.next)
        assertEquals(listOf(Act.PAIR), model.next!!.acts())
        assertNull(buildChecklist(good).next)
    }

    @Test fun theCodeShowsOnlyOnStepSevenOnceTheOthersAreDone() {
        assertTrue(buildChecklist(fresh).steps.all { it.code == null })
        val ready = buildChecklist(good.copy(homeDevices = 0))
        assertEquals(listOf(7), ready.steps.filter { it.code != null }.map { it.number })
        assertFalse(ready.steps[6].detail.contains("code above"))
    }

    @Test fun notificationsOffIsFixedBeforePairing() {
        assertEquals(listOf(Act.ALLOW_NOTIFICATIONS), fresh.copy(notificationsAllowed = false).step(3).acts())
    }

    @Test fun aGrantThatGrantedNothingIsAFailure() {
        assertEquals(listOf(BATTERY), stillMissing({ "granted" }) { listOf(BATTERY) })
        assertTrue(stillMissing({ null }) { emptyList() }.isNotEmpty())
        assertEquals(emptyList<String>(), stillMissing({ "granted\n" }) { emptyList() })
        val row = good.copy(batteryExempt = false, grantFailed = true).step(4)
        assertEquals("Still missing: battery exemption.", row.detail)
        assertEquals(listOf(Act.GRANT, Act.BATTERY_SETTINGS), row.acts())
    }

    @Test fun theBusyStepSaysSoAndNoOtherDoes() {
        val i = good.copy(batteryExempt = false, hiddenDisplay = false, busy = Job.PERMISSIONS)
        assertEquals(Status.Working, i.step(4).status)
        assertFalse(i.step(4).actions.single().enabled)
        assertEquals(good.copy(hiddenDisplay = false).step(5).detail, i.step(5).detail)
        assertFalse(i.step(5).actions.single().enabled)
    }

    @Test fun anAnsweredAutoUpdateAskIsGone() {
        assertNull(good.step(1).note)
        assertFalse(good.step(1).detail.contains("auto-update"))
        val asking = good.copy(autoUpdateAnswered = false).step(1)
        assertEquals(Status.Done, asking.status)
        assertEquals(listOf(Act.PLAY_STORE, Act.AUTO_UPDATE_OFF, Act.OPEN_MYQ), asking.acts())
    }

    @Test fun aSixMinuteOldReadingIsNotTheDoorsState() {
        val old = good.copy(doors = listOf(DoorInput(0, "Garage", DoorSnapshot(DoorPhase.CLOSED, "Closed", now - 6 * 60_000L))))
        val model = buildChecklist(old)
        assertTrue(model.headline, model.headline.startsWith("Last seen closed"))
        assertEquals("Checked 6 minutes ago", model.checked)
        assertEquals("Door closed", buildChecklist(good).headline)
        assertEquals("Checked just now", buildChecklist(good).checked)
    }

    @Test fun theNotificationNeverSaysAllIsWellOverAFault() {
        val faulted = good.copy(doors = listOf(DoorInput(0, "Garage", DoorSnapshot(DoorPhase.UNKNOWN, "Closed", now, "myQ did not show the door"))))
        val notice = notificationText(faulted, now) { "9:14 AM" }
        assertEquals("Garage Agent needs you", notice.title)
        assertTrue(notice.text, notice.text.contains("myQ did not show the door"))
        val down = faulted.copy(hiddenDisplay = false)
        assertTrue(notificationText(down, now) { "9:14 AM" }.trouble)
        assertEquals(Notice("Door closed", "Since 9:14 AM", false), notificationText(good, now) { "9:14 AM" })
    }

    @Test fun theNotificationSaysWhichDoorNeedsAPerson() {
        val closed = DoorSnapshot(DoorPhase.CLOSED, "Closed", now)
        val back = DoorSnapshot(DoorPhase.UNKNOWN, null, now, "myQ does not show this door right now")
        val two = good.copy(doors = listOf(DoorInput(0, "Front", closed), DoorInput(1, "Back", back)))
        assertEquals("Back: problem: myQ does not show this door right now.", notificationText(two, now) { "9:14 AM" }.text)
        val renamed = good.copy(rename = "Bay 1" to "Bay 2")
        assertEquals("Is Bay 2 the old Bay 1?", notificationText(renamed, now) { "9:14 AM" }.text)
    }

    @Test fun checkNowIsNotDroppedByARecentScheduledCheck() {
        val gate = CheckGate()
        assertTrue(gate.request(0L, asked = false))
        assertFalse("joins the one running", gate.request(1_000L, asked = true))
        gate.done()
        assertFalse(gate.request(5_000L, asked = false))
        assertTrue(gate.request(5_000L, asked = true))
    }
}
