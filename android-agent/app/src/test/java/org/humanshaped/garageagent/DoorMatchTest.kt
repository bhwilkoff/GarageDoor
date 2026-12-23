package org.humanshaped.garageagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DoorMatchTest {
    private fun card(name: String) = Card(name, "Closed", Box(1, 1))

    @Test fun aRenamedOnlyDoorKeepsItsSlotAndTheNewNameIsSaved() {
        val plan = matchDoors(mapOf(0 to "Garage"), listOf(card("Big Door")), 1, 8)
        assertEquals(mapOf(0 to "Big Door"), plan.names)
        assertEquals(emptyList<Pair<Int, String>>(), plan.created)
    }

    @Test fun renamingTheFirstOfTwoDoorsOffersToKeepItsTile() {
        val plan = matchDoors(mapOf(0 to "Near", 1 to "Side"), listOf(card("Front"), card("Side")), 2, 8)
        assertEquals(0 to 2, plan.renameOffer)
        assertEquals(listOf(2 to "Front"), plan.created)
    }

    @Test fun aDoorAddedBesideTheOthersIsNotOfferedAsARename() {
        val plan = matchDoors(mapOf(0 to "Near"), listOf(card("Near"), card("Side")), 1, 8)
        assertNull(plan.renameOffer)
        assertEquals(listOf(1 to "Side"), plan.created)
    }

    @Test fun twoCardsWithOneNameMatchNothing() {
        val plan = matchDoors(mapOf(0 to "Near"), listOf(card("Near"), card("Near")), 1, 8)
        assertEquals(emptyList<Pair<Int, Card>>(), plan.seen)
        assertNull(plan.renameOffer)
    }
}
