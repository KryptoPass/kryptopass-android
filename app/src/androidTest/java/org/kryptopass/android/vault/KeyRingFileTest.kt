package org.kryptopass.android.vault

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.android.security.SecurityError
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.vault.storage.AndroidAtomicKeyRingFile

@RunWith(AndroidJUnit4::class)
class KeyRingFileTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(target.cacheDir, "key-ring-file-test-${System.nanoTime()}").apply { mkdirs() }
    private val context = object : ContextWrapper(target) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = root
    }
    private val file = AndroidAtomicKeyRingFile(context, "ring-test")
    private val record = File(root, "ring-test/identity.bin")

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun createNeverOverwritesAndReplaceNeverCreates() {
        assertNull(stored())
        assertEquals(SecurityResult.Failure(SecurityError.NOT_FOUND), file.replace(byteArrayOf(1)))
        assertEquals(SecurityResult.Success(Unit), file.create(byteArrayOf(1)))
        assertEquals(SecurityResult.Failure(SecurityError.ALREADY_EXISTS), file.create(byteArrayOf(2)))
        assertEquals(SecurityResult.Success(Unit), file.replace(byteArrayOf(3)))
        assertArrayEquals(byteArrayOf(3), stored())
        assertEquals(SecurityResult.Success(Unit), file.delete())
        assertNull(stored())
    }

    @Test
    fun anInterruptedWriteLeavesThePreviousRecordOrNone() {
        assertNull(stored())
        val interrupted = File(record.path + ".new")
        interrupted.writeBytes(byteArrayOf(9))
        assertNull(stored())
        assertFalse(interrupted.exists())
        assertEquals(SecurityResult.Success(Unit), file.create(byteArrayOf(1)))

        interrupted.writeBytes(byteArrayOf(9))
        assertArrayEquals(byteArrayOf(1), stored())
        assertFalse(interrupted.exists())
        assertEquals(SecurityResult.Success(Unit), file.replace(byteArrayOf(2)))
        assertArrayEquals(byteArrayOf(2), stored())
    }

    private fun stored(): ByteArray? = (file.read() as SecurityResult.Success).value
}
