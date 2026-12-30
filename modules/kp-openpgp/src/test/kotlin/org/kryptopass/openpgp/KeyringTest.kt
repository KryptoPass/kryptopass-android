package org.kryptopass.openpgp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each operation once, and that the key still opens with its password afterwards. */
class KeyringTest {
    private val keyring = Keyring()
    private fun password(value: String = "one") = value.toCharArray()
    private fun created() = keyring.create(UserId.parse("Synthetic <synthetic@example.invalid>"), password(), Expiry.Never)

    private fun wrong(action: () -> Any?) {
        val failure = try { action(); null } catch (failure: KeyringException) { failure }
        assertEquals(KeyringError.WrongPassphrase, failure?.error)
    }

    @Test fun createsAKey() {
        val given = password()
        val key = keyring.create(UserId.parse("Synthetic <synthetic@example.invalid>"), given, Expiry.fromDays(10))
        assertTrue("The password is wiped", given.all { it == '\u0000' })
        val info = keyring.inspect(key)
        assertEquals("synthetic@example.invalid", info.userIds.single().email)
        assertTrue(info.hasSecret && info.canEncrypt && info.canSign && info.canCertify)
        assertNotNull(info.expiresAt)
        assertEquals(2, info.subkeys.size)
        assertNull(keyring.inspect(keyring.setExpiry(key, password(), Expiry.Never, ExpiryTarget.Primary)).expiresAt)
    }

    /** Signatures of the same second tie, and the old expiry could win without anybody knowing. */
    @Test fun theLastExpiryIsTheOneThatCounts() {
        var key = created()
        for (days in listOf(10, 0, 20, 0, 5, 300, 0)) {
            key = keyring.setExpiry(key, password(), Expiry.fromDays(days), ExpiryTarget.Primary)
            val left = keyring.inspect(key).expiresAt?.let { Math.round((it.time - System.currentTimeMillis()) / (24 * 60 * 60 * 1000.0)).toInt() } ?: 0
            assertEquals(days, left)
        }
    }

    @Test fun changesThePassword() {
        val key = created()
        wrong { keyring.changePassphrase(key, password("wrong"), password("two")) }
        val changed = keyring.changePassphrase(key, password(), password("two"))
        assertEquals(keyring.inspect(key).fingerprint, keyring.inspect(changed).fingerprint)
        wrong { keyring.setExpiry(changed, password(), Expiry.Never, ExpiryTarget.Primary) }
        keyring.setExpiry(changed, password("two"), Expiry.fromDays(5), ExpiryTarget.Primary)
    }

    @Test fun addsAndRevokes() {
        var key = keyring.addSubkey(created(), password(), SubkeyUsage.SIGN, Expiry.fromDays(5))
        val added = keyring.inspect(key).subkeys.single { !it.primary && it.canSign }
        assertEquals(5L, (added.expiresAt!!.time - added.createdAt!!.time) / (24 * 60 * 60 * 1000))
        key = keyring.revokeSubkey(key, password(), added.fingerprint)
        assertTrue(keyring.inspect(key).subkeys.single { it.fingerprint == added.fingerprint }.revoked)

        val other = UserId.parse("Other <other@example.invalid>")
        key = keyring.addUserId(key, password(), other)
        key = keyring.revokeUserId(key, password(), other)
        assertEquals(listOf(false, true), keyring.inspect(key).userIds.map { it.revoked })
        val again = try { keyring.revokeUserId(key, password(), other); null } catch (failure: KeyringException) { failure.error }
        assertEquals(KeyringError.UserIdRevoked, again)

        assertTrue(keyring.revocationCertificate(key, password()).startsWith("-----BEGIN PGP"))
        assertFalse(keyring.inspect(key).revoked)
        assertTrue(keyring.inspect(keyring.revokeKey(key, password())).revoked)
    }
}
