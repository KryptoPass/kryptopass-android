package org.kryptopass.devices

/**
 * What is shown of a device. Only for the eyes: nothing here identifies it or lets it do anything.
 *
 * @param given by the person. @param announced by the device. @param keys that it says it has: 40 or 64 characters in
 *   upper case.
 */
data class DeviceCard(
    val given: DeviceName? = null,
    val announced: DeviceName? = null,
    val lastSeen: Long? = null,
    val keys: List<String> = emptyList(),
) {
    val name: DeviceName? get() = given ?: announced

    override fun toString() = "DeviceCard(keys=${keys.size})"
}

/**
 * @param own what the person calls this phone. Null: whatever Android calls it.
 * @param lastRound only until Sync keeps it: it is of no device.
 */
data class Cards(
    val own: DeviceName? = null,
    val lastRound: Long? = null,
    val devices: Map<DeviceId, DeviceCard> = emptyMap(),
) {
    override fun toString() = "Cards(devices=${devices.size})"
}

fun Cards.renamedSelf(name: DeviceName?): Cards = copy(own = name)

/** Null goes back to the one that it announces. */
fun Cards.renamed(id: DeviceId, name: DeviceName?): Cards = card(id) { it.copy(given = name) }

/** Without a name, the one that there was stays. */
fun Cards.met(id: DeviceId, announced: DeviceName?, at: Long): Cards =
    card(id) { it.copy(announced = announced ?: it.announced, lastSeen = at) }

fun Cards.seen(id: DeviceId, at: Long): Cards = card(id) { it.copy(lastSeen = at) }

/** [keys] are all of them. */
fun Cards.holding(id: DeviceId, keys: List<String>): Cards = card(id) { it.copy(keys = keys) }

fun Cards.holdingAlso(id: DeviceId, key: String): Cards = card(id) { if (key in it.keys) it else it.copy(keys = it.keys + key) }

fun Cards.rounded(at: Long): Cards = copy(lastRound = at)

/** The names stay: the vault still has what that device wrote, and says who it was. */
fun Cards.forgotten(id: DeviceId): Cards =
    if (id in devices) card(id) { it.copy(lastSeen = null, keys = emptyList()) } else this

private fun Cards.card(id: DeviceId, edit: (DeviceCard) -> DeviceCard): Cards =
    copy(devices = devices + (id to edit(devices[id] ?: DeviceCard())))
