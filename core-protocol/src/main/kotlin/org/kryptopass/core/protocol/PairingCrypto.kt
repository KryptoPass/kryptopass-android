package org.kryptopass.core.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters

/** Pairing operation mode bound into the Noise prologue and canonical context. */
enum class PairingMode(val wireValue: Int) {
    PAIRING(1),
    RECONNECT(2),
}

/** The canonical identity-proof signer role. */
enum class PairingRole(val wireValue: Int) {
    INITIATOR(0),
    RESPONDER(1),
}

/** Owns a short-lived sensitive byte buffer and redacts all diagnostics. */
class SensitiveBytes private constructor(private var bytes: ByteArray?) : AutoCloseable {
    /**
     * Copies the bytes for immediate use by the reviewed protocol backend.
     * The caller owns the returned copy and must wipe it when finished.
     */
    @Synchronized
    fun copyForProtocolUse(): ByteArray =
        bytes?.copyOf() ?: throw IllegalStateException("sensitive bytes were cleared")

    /** Wipes the owned copy. Call when the consumer has finished with it. */
    @Synchronized
    override fun close() {
        bytes?.fill(0)
        bytes = null
    }

    override fun toString(): String = "SensitiveBytes([redacted])"

    companion object {
        internal fun takeOwnership(bytes: ByteArray): SensitiveBytes = SensitiveBytes(bytes)
    }
}

/** A redacted, closeable bootstrap invitation held outside active session frames. */
class PairingInvitation private constructor(
    private val inviteIdBytes: ByteArray,
    private val tokenBytes: ByteArray,
    /** Raw unsigned uint64 timestamp as represented by Kotlin's unsigned type. */
    val expiresAtUnixMs: ULong,
) : AutoCloseable {
    private var closed = false

    /** Defensive copy of the public invitation ID. */
    fun inviteId(): ByteArray = synchronized(this) { inviteIdBytes.copyOf() }

    /** Hashes the token with the protocol's domain separation without exposing it. */
    fun tokenHash(): InvitationTokenHash = synchronized(this) {
        ensureOpen()
        InvitationTokenHash.fromToken(tokenBytes)
    }

    /**
     * Encodes the invitation as an out-of-band QR/bootstrap protobuf object.
     * The returned bytes contain the bearer token; the caller must wipe them
     * after use. Wire's immutable ByteString may also retain a JVM copy until
     * garbage collection, so this method cannot promise complete erasure.
     */
    fun toQrBytes(): ByteArray = synchronized(this) {
        ensureOpen()
        val tokenCopy = tokenBytes.copyOf()
        try {
            // Generated Wire messages and ByteString are immutable and can
            // retain another token copy until garbage collection.
            val invite = org.kryptopass.protocol.v1.PairingInvite(
                invite_id = okio.ByteString.of(*inviteIdBytes),
                single_use_token = okio.ByteString.of(*tokenCopy),
                expires_at_unix_ms = expiresAtUnixMs.toLong(),
                protocol_version = ProtocolLimits.VERSION,
            )
            val encoded = org.kryptopass.protocol.v1.PairingInvite.ADAPTER.encode(invite)
            if (encoded.size > ProtocolLimits.MAX_PAIRING_INVITE_SIZE) {
                throw ProtocolException(ProtocolErrorCode.FRAME_TOO_LARGE)
            }
            encoded
        } finally {
            tokenCopy.fill(0)
        }
    }

    /** Wipes the in-memory token copy owned by this invitation. */
    @Synchronized
    override fun close() {
        if (!closed) {
            tokenBytes.fill(0)
            closed = true
        }
    }

    override fun toString(): String = "PairingInvitation([redacted])"

    private fun ensureOpen() {
        if (closed) throw IllegalStateException("invitation was cleared")
    }

    internal fun tokenCopyForProtocolUse(): ByteArray = synchronized(this) {
        ensureOpen()
        tokenBytes.copyOf()
    }

    companion object {
        /** Validates and stores defensive, closeable copies of the supplied invite ID and token. */
        @JvmStatic
        fun create(inviteId: ByteArray, singleUseToken: ByteArray, expiresAtUnixMs: ULong): PairingInvitation {
            requireIdValue(inviteId, INVITE_ID_SIZE, "invite_id")
            requireIdValue(singleUseToken, TOKEN_SIZE, "single_use_token")
            if (expiresAtUnixMs == 0uL) throw ProtocolException(ProtocolErrorCode.INVALID_FIELD, "expires_at_unix_ms")
            return PairingInvitation(inviteId.copyOf(), singleUseToken.copyOf(), expiresAtUnixMs)
        }

        /**
         * Decodes a bounded out-of-band invitation. The supplied bytes contain
         * the bearer token; callers should wipe them after use. Wire's decoded
         * immutable ByteString may remain in memory until garbage collection.
         */
        @JvmStatic
        fun fromQrBytes(bytes: ByteArray): PairingInvitation {
            if (bytes.size > ProtocolLimits.MAX_PAIRING_INVITE_SIZE) {
                throw ProtocolException(ProtocolErrorCode.FRAME_TOO_LARGE)
            }
            val invite = try {
                org.kryptopass.protocol.v1.PairingInvite.ADAPTER.decode(bytes)
            } catch (_: Exception) {
                throw ProtocolException(ProtocolErrorCode.MALFORMED_PAYLOAD)
            }
            if (invite.protocol_version != ProtocolLimits.VERSION) {
                throw ProtocolException(ProtocolErrorCode.UNSUPPORTED_VERSION)
            }
            val id = invite.invite_id.toByteArray()
            val token = invite.single_use_token.toByteArray()
            try {
                return create(id, token, invite.expires_at_unix_ms.toULong())
            } finally {
                token.fill(0)
            }
        }

        private fun requireIdValue(value: ByteArray, size: Int, field: String) {
            if (value.size != size || value.all { it == 0.toByte() }) {
                throw ProtocolException(ProtocolErrorCode.INVALID_FIELD, field)
            }
        }

        private const val INVITE_ID_SIZE = 16
        private const val TOKEN_SIZE = 32
    }
}

/** Redacted token hash used in the canonical pairing context. */
class InvitationTokenHash private constructor(private val bytes: ByteArray) {
    /** Defensive copy of the domain-separated token hash. */
    fun copyBytes(): ByteArray = bytes.copyOf()

    override fun toString(): String = "InvitationTokenHash([redacted])"

    companion object {
        private const val TOKEN_SIZE = 32

        /** SHA-256(`org.kryptopass.invitation-token-hash.v1\0` || raw token). */
        @JvmStatic
        fun fromToken(rawToken: ByteArray): InvitationTokenHash {
            if (rawToken.size != TOKEN_SIZE) throw ProtocolException(ProtocolErrorCode.INVALID_FIELD, "single_use_token")
            return InvitationTokenHash(PairingCrypto.computeInvitationTokenHash(rawToken))
        }
    }
}

/** Immutable, redacted wrapper for the canonical context bytes signed by device identities. */
class CanonicalContext internal constructor(
    private val mode: PairingMode,
    encoded: ByteArray,
    finalNoiseHash: ByteArray,
) {
    private val encodedBytes = encoded.copyOf()
    private val finalNoiseHashBytes = finalNoiseHash.copyOf()

    /** Returns a defensive copy for proof signing and SAS derivation. */
    fun encode(): ByteArray = encodedBytes.copyOf()

    /** Internal defensive copy so SAS cannot be derived with a different salt than C. */
    internal fun finalNoiseHashCopy(): ByteArray = finalNoiseHashBytes.copyOf()

    /** Constructs the versioned proof message for one participant role. */
    fun proofMessage(role: PairingRole): ByteArray =
        PairingCrypto.identityProofMessage(role, this)

    override fun toString(): String = "CanonicalContext(mode=$mode, bytes=[redacted])"
}

/** Canonical byte encodings and cryptographic derivations shared with Rust. */
object PairingCrypto {
    private val tokenHashDomain = "org.kryptopass.invitation-token-hash.v1\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val deviceIdDomain = "org.kryptopass.device-id.v1\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val prologueDomain = "org.kryptopass.noise-prologue.v1\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val contextDomain = "org.kryptopass.pairing.context.v1\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val proofDomain = "org.kryptopass.pairing.identity-proof.v1\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val sasInfo = "org.kryptopass.pairing.sas-emoji.v1\u0000".toByteArray(StandardCharsets.US_ASCII)

    /** SHA-256(`org.kryptopass.device-id.v1\0` || Ed25519 public key). */
    @JvmStatic
    fun deviceId(signingPublicKey: ByteArray): ByteArray {
        if (signingPublicKey.size != 32) throw ProtocolException(ProtocolErrorCode.INVALID_FIELD, "signing_public_key")
        return sha256(deviceIdDomain, signingPublicKey)
    }

    /** Returns the invitation token hash used in C; raw token remains out of C. */
    @JvmStatic
    fun invitationTokenHash(rawToken: ByteArray): InvitationTokenHash = InvitationTokenHash.fromToken(rawToken)

    internal fun computeInvitationTokenHash(rawToken: ByteArray): ByteArray =
        sha256(tokenHashDomain, rawToken)

    /**
     * Builds the Noise prologue. Pairing uses the invitation's raw token only
     * inside this local context; reconnect binds zero invitation fields. The
     * returned bytes are redacted and closeable because a pairing prologue
     * contains the bearer token.
     */
    @JvmStatic
    fun buildPrologue(
        mode: PairingMode,
        sessionId: ByteArray,
        invitation: PairingInvitation? = null,
    ): SensitiveBytes {
        requireId(sessionId, SESSION_ID_SIZE, "session_id")
        val inviteId: ByteArray
        val token: ByteArray
        val expiresAt: ULong
        if (mode == PairingMode.PAIRING) {
            val invite = invitation ?: throw ProtocolException(ProtocolErrorCode.INVALID_FIELD, "invitation")
            inviteId = invite.inviteId()
            token = invite.tokenCopyForProtocolUse()
            expiresAt = invite.expiresAtUnixMs
        } else {
            if (invitation != null) throw ProtocolException(ProtocolErrorCode.INVALID_FIELD, "invitation")
            inviteId = ByteArray(INVITE_ID_SIZE)
            token = ByteArray(TOKEN_SIZE)
            expiresAt = 0uL
        }
        try {
            val encoded = ByteBuffer.allocate(
                prologueDomain.size + 4 + 1 + SESSION_ID_SIZE + INVITE_ID_SIZE + TOKEN_SIZE + 8,
            ).order(ByteOrder.BIG_ENDIAN)
                .put(prologueDomain)
                .putInt(ProtocolLimits.VERSION)
                .put(mode.wireValue.toByte())
                .put(sessionId)
                .put(inviteId)
                .put(token)
                .putLong(expiresAt.toLong())
                .array()
            return SensitiveBytes.takeOwnership(encoded)
        } finally {
            token.fill(0)
            if (mode == PairingMode.PAIRING) inviteId.fill(0)
        }
    }

    /** Builds the exact canonical `C` bytes used for identity proofs and SAS. */
    @JvmStatic
    fun canonicalContext(
        mode: PairingMode,
        sessionId: ByteArray,
        invitation: PairingInvitation?,
        finalNoiseHash: ByteArray,
        staticInitiator: ByteArray,
        staticResponder: ByteArray,
        signingInitiator: ByteArray,
        signingResponder: ByteArray,
    ): CanonicalContext {
        requireLength(sessionId, SESSION_ID_SIZE, "session_id")
        requireLength(finalNoiseHash, HASH_SIZE, "final_noise_hash")
        requireLength(staticInitiator, PUBLIC_KEY_SIZE, "static_initiator")
        requireLength(staticResponder, PUBLIC_KEY_SIZE, "static_responder")
        requireLength(signingInitiator, PUBLIC_KEY_SIZE, "signing_initiator")
        requireLength(signingResponder, PUBLIC_KEY_SIZE, "signing_responder")

        val sessionIdSnapshot = sessionId.copyOf()
        val finalNoiseHashSnapshot = finalNoiseHash.copyOf()
        val staticInitiatorSnapshot = staticInitiator.copyOf()
        val staticResponderSnapshot = staticResponder.copyOf()
        val signingInitiatorSnapshot = signingInitiator.copyOf()
        val signingResponderSnapshot = signingResponder.copyOf()
        try {
            requireId(sessionIdSnapshot, SESSION_ID_SIZE, "session_id")
            requireLength(finalNoiseHashSnapshot, HASH_SIZE, "final_noise_hash")
            requireLength(staticInitiatorSnapshot, PUBLIC_KEY_SIZE, "static_initiator")
            requireLength(staticResponderSnapshot, PUBLIC_KEY_SIZE, "static_responder")
            requireLength(signingInitiatorSnapshot, PUBLIC_KEY_SIZE, "signing_initiator")
            requireLength(signingResponderSnapshot, PUBLIC_KEY_SIZE, "signing_responder")

            val inviteId: ByteArray
            val tokenHash: ByteArray
            val expiry: ULong
            if (mode == PairingMode.PAIRING) {
                val invite = invitation ?: throw ProtocolException(ProtocolErrorCode.INVALID_FIELD, "invitation")
                inviteId = invite.inviteId()
                val tokenCopy = invite.tokenCopyForProtocolUse()
                try {
                    tokenHash = InvitationTokenHash.fromToken(tokenCopy).copyBytes()
                } finally {
                    tokenCopy.fill(0)
                }
                expiry = invite.expiresAtUnixMs
            } else {
                if (invitation != null) throw ProtocolException(ProtocolErrorCode.INVALID_FIELD, "invitation")
                inviteId = ByteArray(INVITE_ID_SIZE)
                tokenHash = ByteArray(HASH_SIZE)
                expiry = 0uL
            }

            try {
                val encoded = ByteBuffer.allocate(
                    contextDomain.size + 4 + 1 + SESSION_ID_SIZE + INVITE_ID_SIZE + HASH_SIZE + 8 +
                        HASH_SIZE + PUBLIC_KEY_SIZE * 4,
                ).order(ByteOrder.BIG_ENDIAN)
                    .put(contextDomain)
                    .putInt(ProtocolLimits.VERSION)
                    .put(mode.wireValue.toByte())
                    .put(sessionIdSnapshot)
                    .put(inviteId)
                    .put(tokenHash)
                    .putLong(expiry.toLong())
                    .put(finalNoiseHashSnapshot)
                    .put(staticInitiatorSnapshot)
                    .put(staticResponderSnapshot)
                    .put(signingInitiatorSnapshot)
                    .put(signingResponderSnapshot)
                    .array()
                return CanonicalContext(mode, encoded, finalNoiseHashSnapshot)
            } finally {
                tokenHash.fill(0)
                if (mode == PairingMode.PAIRING) inviteId.fill(0)
            }
        } finally {
            sessionIdSnapshot.fill(0)
            finalNoiseHashSnapshot.fill(0)
            staticInitiatorSnapshot.fill(0)
            staticResponderSnapshot.fill(0)
            signingInitiatorSnapshot.fill(0)
            signingResponderSnapshot.fill(0)
        }
    }

    /** `proof-domain || signer-role || C`, where initiator=0 and responder=1. */
    @JvmStatic
    fun identityProofMessage(role: PairingRole, context: CanonicalContext): ByteArray {
        val encodedContext = context.encode()
        return try {
            ByteBuffer.allocate(proofDomain.size + 1 + encodedContext.size)
                .put(proofDomain)
                .put(role.wireValue.toByte())
                .put(encodedContext)
                .array()
        } finally {
            encodedContext.fill(0)
        }
    }

    /** Derives the seven Matrix v1.16 emoji indices from `HKDF(finalH, C, info, 6)`. */
    @JvmStatic
    fun deriveSasIndices(context: CanonicalContext): IntArray {
        val contextBytes = context.encode()
        val finalNoiseHash = context.finalNoiseHashCopy()
        val output = ByteArray(6)
        try {
            val hkdf = HKDFBytesGenerator(SHA256Digest())
            hkdf.init(HKDFParameters(contextBytes, finalNoiseHash, sasInfo))
            hkdf.generateBytes(output, 0, output.size)
            val result = IntArray(SAS_EMOJI_COUNT)
            var accumulated = 0L
            var bitCount = 0
            var resultIndex = 0
            for (byte in output) {
                accumulated = (accumulated shl 8) or (byte.toInt() and 0xff).toLong()
                bitCount += 8
                while (bitCount >= 6 && resultIndex < result.size) {
                    bitCount -= 6
                    result[resultIndex++] = ((accumulated ushr bitCount) and 0x3f).toInt()
                }
            }
            return result
        } finally {
            contextBytes.fill(0)
            finalNoiseHash.fill(0)
            output.fill(0)
        }
    }

    /** Returns the seven displayable Matrix-catalog entries for the derived SAS. */
    @JvmStatic
    fun deriveSas(context: CanonicalContext): List<SasEmoji> =
        deriveSasIndices(context).map(MatrixSasCatalog::at)

    private fun sha256(domain: ByteArray, value: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(domain)
        return digest.digest(value)
    }

    private fun requireId(value: ByteArray, expectedSize: Int, field: String) {
        requireLength(value, expectedSize, field)
        if (value.all { it == 0.toByte() }) throw ProtocolException(ProtocolErrorCode.INVALID_FIELD, field)
    }

    private fun requireLength(value: ByteArray, expectedSize: Int, field: String) {
        if (value.size != expectedSize) throw ProtocolException(ProtocolErrorCode.INVALID_FIELD, field)
    }

    private const val SESSION_ID_SIZE = 16
    private const val INVITE_ID_SIZE = 16
    private const val TOKEN_SIZE = 32
    private const val HASH_SIZE = 32
    private const val PUBLIC_KEY_SIZE = 32
    private const val SAS_EMOJI_COUNT = 7
}
