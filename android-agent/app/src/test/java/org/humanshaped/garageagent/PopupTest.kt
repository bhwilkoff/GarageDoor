package org.humanshaped.garageagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A pop-up over myQ is closed only by a button that cannot mean "move the door". */
class PopupTest {
    /** The button the agent would press on a pop-up showing these texts, buttons included. */
    private fun pressed(vararg texts: String, doors: List<String> = listOf("Bay 1")): String? =
        Popups.choose(texts.mapNotNull { Popups.label(it) }, texts.toList(), doors)

    @Test fun anOrdinaryPopupIsStillClosed() {
        assertEquals("dismiss", pressed("Are you enjoying this app?", "Yes", "Dismiss"))
        assertEquals("close", pressed("See what's new in myQ", "Close"))
        assertEquals("ok", pressed("Your account was updated.", "OK"))
    }

    @Test fun aFrozenAppBoxIsStillToldToWait() {
        assertEquals("wait", pressed("myQ isn't responding", "Close app", "Wait"))
    }

    @Test fun aQuestionAboutTheDoorByNameIsNeverAnsweredYes() {
        assertNull(pressed("Bay 1 has been open for 10 minutes.", "Close", "Keep open"))
        assertNull(pressed("Move Bay 1 now?", "OK"))
        assertEquals("cancel", pressed("Move Bay 1 now?", "OK", "Cancel"))
    }

    @Test fun aQuestionAboutOpeningOrClosingIsNeverAnsweredYes() {
        assertNull(pressed("Left open since 9:00. Close it now?", "Continue", doors = emptyList()))
        assertEquals("not now", pressed("Close it now?", "Continue", "Not now", doors = emptyList()))
    }

    @Test fun theGarageRuleStillHolds() {
        assertNull(pressed("Close the garage door?", "OK"))
    }
}
