package org.kryptopass.settings

import okio.ByteString

/** What the file holds. [Absent] is not [SettingsValues.Factory]: the first time, something has to be written. */
internal sealed interface Stored {
    data object Absent : Stored

    /** @param unknown what a later version wrote and this one does not know: it is written back. */
    data class Present(val values: SettingsValues, val unknown: ByteString = ByteString.EMPTY) : Stored {
        // Nobody knows what a later version puts there.
        override fun toString() = "Present($values, unknown=${unknown.size} bytes)"
    }
}
