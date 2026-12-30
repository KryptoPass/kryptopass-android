package org.kryptopass.devices

import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.devices.wire.CardContent
import org.kryptopass.devices.wire.CardsContent
import org.kryptopass.sealedfile.FileFormat

/** What the file holds. @param unknown and [unknownOfCard] what a later version wrote: it is written back. */
internal data class KeptCards(
    val cards: Cards = Cards(),
    val unknown: ByteString = ByteString.EMPTY,
    val unknownOfCard: Map<DeviceId, ByteString> = emptyMap(),
) {
    override fun toString() = "KeptCards($cards)"
}

internal object CardsCodec {
    val FORMAT = FileFormat(1, ::encode) { _, body -> decode(body) }
    private val FINGERPRINT = Regex("[0-9A-F]{40}|[0-9A-F]{64}")

    fun encode(kept: KeptCards): ByteArray = CardsContent(
        own = kept.cards.own?.text,
        last_round = kept.cards.lastRound,
        devices = kept.cards.devices.map { (id, card) ->
            CardContent(
                id = id.copyBytes().toByteString(), given = card.given?.text, announced = card.announced?.text,
                last_seen = card.lastSeen, keys = card.keys, unknownFields = kept.unknownOfCard[id] ?: ByteString.EMPTY,
            )
        },
        unknownFields = kept.unknown,
    ).encode()

    /** An entry or a fingerprint that is not valid is skipped, and the rest stay. @throws Exception if the body is not one. */
    fun decode(body: ByteArray): KeptCards {
        val read = CardsContent.ADAPTER.decode(body)
        val devices = LinkedHashMap<DeviceId, DeviceCard>()
        val unknown = HashMap<DeviceId, ByteString>()
        for (entry in read.devices) {
            val id = entry.id?.let { runCatching { DeviceId(it.toByteArray()) }.getOrNull() } ?: continue
            devices[id] = DeviceCard(
                entry.given?.let(DeviceName::of), entry.announced?.let(DeviceName::of), entry.last_seen,
                entry.keys.filter(FINGERPRINT::matches),
            )
            unknown[id] = entry.unknownFields
        }
        return KeptCards(Cards(read.own?.let(DeviceName::of), read.last_round, devices), read.unknownFields, unknown)
    }
}
