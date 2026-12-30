package org.kryptopass.connection

import java.util.concurrent.TimeUnit
import org.kryptopass.transport.DURABLE_RECOVERY_MODE

// Times and sizes, tuned on real devices.
internal const val SYNC_RENEWAL_DELAY_MS = 3_000L
internal const val INVITATION_LIFETIME_MILLIS = 5 * 60 * 1000L
internal const val SESSION_TIMEOUT_MS = 120_000L
// Short enough that an unreachable LAN address falls back to the relay quickly.
internal const val AUTO_LAN_TIMEOUT_MS = 8_000L
/** How long the offered LAN addresses get to answer before the relay is tried. */
internal const val LAN_RACE_TIMEOUT_MS = 3_000L
internal const val MAX_RESUME_CONNECT_MILLIS = 30_000L
internal const val SESSION_VERSION = 1
internal const val CONTINUOUS_SYNC_ROUNDS_VERSION = 1
internal const val SESSION_IO_TIMEOUT_MS = 3_000L
internal const val HELLO_TIMEOUT_NANOS = 30_000_000_000L
internal const val TRUST_CHECK_INTERVAL_NANOS = 1_000_000_000L
internal const val VAULT_KEYS_VERSION = 1
/** What the peer is told when no key can be received. 1 and 2 are other reasons that no longer happen here. */
internal const val KEY_TRANSFER_UNAVAILABLE_OTHER = 3
internal const val MAX_VAULT_KEYS = 8
internal val PENDING_HELLO_GRACE_NANOS = TimeUnit.SECONDS.toNanos(20)
internal const val RECEIVE_POLL_NANOS = 250_000_000L
internal const val SYNC_OUTBOUND_POLL_NANOS = 1_000_000L
internal const val MAX_RECEIVE_TIMEOUT_MILLIS = 250L
internal const val PING_INTERVAL_NANOS = 3_000_000_000L
internal const val PONG_TIMEOUT_NANOS = 6_000_000_000L
internal const val NANOS_PER_MILLI = 1_000_000L
internal const val MAX_PENDING_PONGS = 32
internal const val MAX_RECOVERY_ATTEMPTS = 5
internal const val MAX_DURABLE_DRAIN_SECONDS = 8L
internal const val DRAIN_POLL_MILLIS = 25L
internal const val MANUAL_DISCOVERY_TIMEOUT_MILLIS = 30_000L
internal const val MAX_AUTO_TRIED_ENDPOINT_KEYS = 1_024
internal const val CACHED_RECOVERY_SERVICE_NAME = "cached-durable-route"
internal const val DURABLE_MODE = DURABLE_RECOVERY_MODE
internal const val LOWER_HEX = "0123456789abcdef"
internal val LOWER_HEX_PATTERN = Regex("[0-9a-f]*")
internal val INTERNET_ROOM_ID = Regex("[0-9a-f]{64}")
internal const val INTERNET_ROOM_BYTES = 32
internal const val RECOVERY_WINDOW_MILLIS = 5 * 60_000L
internal const val RECOVERY_WINDOW_NANOS = 300_000_000_000L
internal const val STABLE_CONNECTION_RESET_NANOS = 30_000_000_000L
internal val RECOVERY_BACKOFF_MILLIS = longArrayOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L)
