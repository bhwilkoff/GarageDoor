package org.humanshaped.garageagent

/** How one reading of myQ's cards lines up with the doors Apple Home already knows. */
data class DoorPlan(
    /** Each card that belongs to a door, by slot. */
    val seen: List<Pair<Int, Card>>,
    val created: List<Pair<Int, String>>,
    /** Names to save: learned for the first time, or changed in myQ. */
    val names: Map<Int, String>,
    val nextSlot: Int,
    /** (old slot, new slot) when exactly one door vanished as exactly one appeared. */
    val renameOffer: Pair<Int, Int>?,
    val ignored: List<String>,
)

/**
 * Doors are matched by their name in myQ, never by position. [known] is slot to saved name.
 * Slots are never reused, so a new door can't inherit a removed door's name or room in Home.
 */
fun matchDoors(known: Map<Int, String?>, cards: List<Card>, nextSlot: Int, maxSlot: Int): DoorPlan {
    val dupes = duplicateNames(cards)
    val doors = LinkedHashMap(known.toSortedMap())
    val seen = mutableListOf<Pair<Int, Card>>()
    val created = mutableListOf<Pair<Int, String>>()
    val names = mutableMapOf<Int, String>()
    val ignored = mutableListOf<String>()
    var next = nextSlot
    for ((i, card) in cards.withIndex()) {
        val name = card.name
        if (name != null && name in dupes) continue
        var slot = doors.entries.firstOrNull { it.value != null && it.value == name }?.key
        if (slot == null && cards.size == 1 && known.size == 1) slot = 0
        if (slot == null && name != null && i == 0 && 0 in doors && doors[0] == null) slot = 0
        if (slot == null && name != null) {
            val fresh = maxOf(next, (doors.keys.maxOrNull() ?: 0) + 1)
            if (fresh > maxSlot) { ignored.add(name); continue }
            slot = fresh
            next = fresh + 1
            doors[slot] = name
            created.add(slot to name)
        }
        if (slot == null) continue
        if (name != null && known[slot] != name) {
            doors[slot] = name
            names[slot] = name
        }
        seen.add(slot to card)
    }
    val seenSlots = seen.map { it.first }.toSet()
    val missing = known.filter { it.key !in seenSlots && it.value != null && it.value !in dupes }.keys
    val offer = if (missing.size == 1 && created.size == 1) missing.single() to created.single().first else null
    return DoorPlan(seen, created, names, next, offer, ignored)
}
