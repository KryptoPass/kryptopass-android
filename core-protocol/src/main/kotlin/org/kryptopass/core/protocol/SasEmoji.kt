package org.kryptopass.core.protocol

/** One entry in the display-only Matrix v1.16 SAS emoji catalog; the shared core derives the SAS. */
data class SasEmoji(val index: Int, val emoji: String, val name: String)
