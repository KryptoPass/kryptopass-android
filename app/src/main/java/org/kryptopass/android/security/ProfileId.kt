package org.kryptopass.android.security

/** Canonical, path-independent identifier for an app-local profile. */
class ProfileId private constructor(val value: String) {
    internal fun canonicalBytes(): ByteArray = value.toByteArray(Charsets.US_ASCII)

    override fun equals(other: Any?): Boolean = other is ProfileId && value == other.value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = "ProfileId(<redacted>)"

    companion object {
        private const val MAX_LENGTH = 128

        /** Accepts only a bounded ASCII identifier that cannot affect a file path or key alias. */
        fun parse(value: String): SecurityResult<ProfileId> {
            if (value.isEmpty() || value.length > MAX_LENGTH) {
                return failure(SecurityError.INVALID_PROFILE_ID)
            }
            if (value.any { character ->
                    character !in 'a'..'z' &&
                        character !in 'A'..'Z' &&
                        character !in '0'..'9' &&
                        character != '-' &&
                        character != '_'
                }
            ) {
                return failure(SecurityError.INVALID_PROFILE_ID)
            }
            return SecurityResult.Success(ProfileId(value))
        }
    }
}
