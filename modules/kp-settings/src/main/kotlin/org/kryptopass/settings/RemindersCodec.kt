package org.kryptopass.settings

import okio.ByteString
import org.kryptopass.sealedfile.FileFormat
import org.kryptopass.settings.wire.RemindersContent

/** What the file of the reminders holds. @param unknown what a later version wrote: it is written back. */
internal data class KeptReminders(val reminders: Reminders = Reminders(), val unknown: ByteString = ByteString.EMPTY) {
    override fun toString() = "KeptReminders($reminders, unknown=${unknown.size} bytes)"
}

internal object RemindersCodec {
    val FORMAT = FileFormat(1, ::encode) { _, body -> decode(body) }

    fun encode(kept: KeptReminders): ByteArray = with(kept.reminders) {
        RemindersContent(
            vault_saved = vaultSaved, keys_saved = keysSaved,
            pulled_to_end = gestures.toEnd, pulled_to_start = gestures.toStart, languages = languages, unknownFields = kept.unknown,
        ).encode()
    }

    /** @throws Exception if the body is not one. */
    fun decode(body: ByteArray): KeptReminders {
        val read = RemindersContent.ADAPTER.decode(body)
        return KeptReminders(
            Reminders(read.vault_saved, read.keys_saved, Gestures(read.pulled_to_end ?: 0, read.pulled_to_start ?: 0), read.languages),
            read.unknownFields,
        )
    }
}
