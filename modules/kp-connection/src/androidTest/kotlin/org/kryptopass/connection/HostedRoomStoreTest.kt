package org.kryptopass.connection

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HostedRoomStoreTest {
    @Test fun aRoomSavedWhileTheOldOnesAreDroppedStays() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-${UUID.randomUUID()}"
        val rooms = HostedRoomStore(context, name)
        try {
            assertTrue(rooms.save(HostedRoom("aa", "wss://old.example.org", "11")))
            val new = HostedRoom("aa", "wss://new.example.org", "22")
            lateinit var saving: Thread
            assertTrue(rooms.drop { old ->
                saving = thread { rooms.save(new) }
                // It cannot get in until the old ones are gone.
                saving.join(500)
                assertTrue(saving.isAlive)
                old
            })
            saving.join()
            assertEquals(listOf(new), rooms.all())
        } finally {
            context.deleteSharedPreferences("kryptopass-hosted-rooms-$name")
        }
    }
}
