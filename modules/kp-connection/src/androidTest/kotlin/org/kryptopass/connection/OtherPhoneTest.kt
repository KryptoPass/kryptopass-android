package org.kryptopass.connection

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.openpgp.Expiry
import org.kryptopass.openpgp.UserId

/**
 * Not a test by itself: it is the other phone while the app is tried by hand in a second emulator. It says its code in the log, takes
 * the drawings as good, sends its key (password `one`) and syncs an item called `From the other phone`. How: README.md.
 */
@RunWith(AndroidJUnit4::class)
class OtherPhoneTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun say(what: String) = Log.i("OtherPhone", what)

    @Test fun beTheOtherPhone() {
        val minutes = InstrumentationRegistry.getArguments().getString("otherPhoneMinutes")?.toLongOrNull()
        assumeTrue("Only when it is asked for", minutes != null)
        SharedCore.start(true)
        val phone = TestPhone("other")
        try {
            runBlocking { withTimeoutOrNull(checkNotNull(minutes) * 60_000) { live(phone) } }
        } finally {
            phone.end()
        }
    }

    private suspend fun live(phone: TestPhone) {
        val made = phone.pgp.create(UserId.parse("Synthetic <synthetic@example.invalid>"), "one".toCharArray(), Expiry.Never) as KeyAnswer.Done
        withContext(Dispatchers.IO) { phone.vault().create(itemState("From the other phone"), itemDocument(), listOf(made.value.fingerprint)) }
        val connection = phone.connection
        connection.renameSelf("Otro teléfono")
        connection.foreground(true)
        connection.show()
        say("code=${(connection.linking.value as LinkingState.Showing).code}")
        val asked = connection.linking.first { it !is LinkingState.Showing && it != LinkingState.Joining }
        assertTrue("$asked", asked is LinkingState.Comparing)
        say("drawings=${(asked as LinkingState.Comparing).symbols.joinToString { it.name }}")
        connection.answer(true)
        val end = connection.linking.first { it is LinkingState.Linked || it is LinkingState.Failed }
        say("linking=$end")
        val other = (end as LinkingState.Linked).idHex
        // Until somebody waits for it there.
        while (true) {
            val sent = connection.sendKey(other)
            say("key=$sent")
            if (sent is Reply.Done) break
            delay(3_000)
        }
        say("sync=${connection.sync(other, true)}")
        var last: Any? = null
        while (true) {
            val now = phone.titles().values.sorted() to connection.sync.value.copy(lastRoundAtMillis = null)
            if (now != last) say("titles=${now.first} ${now.second}")
            last = now
            delay(1_000)
        }
    }
}
