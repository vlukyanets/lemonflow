package io.github.vlukyanets.lemonflow.domain.backup

import io.github.vlukyanets.lemonflow.domain.crypto.ChunkException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class BackupFileTest {

    // Few iterations keep the tests fast; the count travels in the file.
    private val iterations = 1_000

    // Several chunks, the last one partial.
    private val payload = """{"tables":{"item":[["a","Report"]]}}""".repeat(5_000).toByteArray()
    private val password = "correct horse".toCharArray()

    private fun sealed(bytes: ByteArray = payload): ByteArray {
        val out = ByteArrayOutputStream()
        BackupFile.sealing(out, password, iterations).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun open(file: ByteArray, password: CharArray = this.password): ByteArray =
        BackupFile.opening(ByteArrayInputStream(file), password).use { it.readBytes() }

    private fun reason(block: () -> Unit) = assertFailsWith<BackupException> { block() }.reason

    @Test
    fun `a sealed file opens with its password`() {
        assertContentEquals(payload, open(sealed()))
        assertContentEquals(ByteArray(0), open(sealed(ByteArray(0))))
    }

    @Test
    fun `the payload is not readable in the file`() {
        assertFalse(String(sealed(), Charsets.ISO_8859_1).contains("Report"))
    }

    @Test
    fun `a sealed file is told apart from an unencrypted one`() {
        assertTrue(BackupFile.isSealed(sealed()))
        assertFalse(BackupFile.isSealed(payload))
        assertFalse(BackupFile.isSealed("PK\u0003\u0004".toByteArray()))
        assertFalse(BackupFile.isSealed("LF".toByteArray()))
        assertFalse(BackupFile.isSealed(ByteArray(0)))
    }

    @Test
    fun `each seal uses a fresh salt`() {
        assertNotEquals(sealed().toList(), sealed().toList())
    }

    @Test
    fun `a wrong password is told apart from a file that is not a backup`() {
        assertEquals(BackupException.Reason.WRONG_PASSWORD, reason { open(sealed(), "wrong".toCharArray()) })
        assertEquals(BackupException.Reason.NOT_A_BACKUP, reason { open("hello, world, not a backup at all".toByteArray()) })
        assertEquals(BackupException.Reason.NOT_A_BACKUP, reason { open(ByteArray(0)) })
        assertEquals(BackupException.Reason.NOT_A_BACKUP, reason { open(sealed().copyOf(30)) })
    }

    @Test
    fun `a changed byte in the header or the first chunk reads as a wrong password`() {
        val file = sealed()
        // Iterations, salt, first chunk: all authenticated.
        for (index in listOf(8, 10, 30)) {
            val damaged = file.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertEquals(BackupException.Reason.WRONG_PASSWORD, reason { open(damaged) })
        }
    }

    @Test
    fun `a file damaged or cut short further on fails while reading`() {
        val file = sealed()
        val damaged = file.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertFailsWith<ChunkException> { open(damaged) }
        // Cut at a chunk boundary: the chunk before the cut wasn't sealed as the last one.
        val cut = file.copyOf(25 + 2 * (64 * 1024 + 16))
        assertFailsWith<ChunkException> { open(cut) }
    }

    @Test
    fun `a newer format version is refused as such and the first format as another version`() {
        assertEquals(BackupException.Reason.NEWER_FORMAT, reason { open(sealed().also { it[4] = 3 }) })
        assertEquals(BackupException.Reason.OTHER_SCHEMA, reason { open(sealed().also { it[4] = 1 }) })
    }

    @Test
    fun `an absurd iteration count is refused before deriving a key`() {
        val file = sealed().also { it[5] = 0x7f }
        assertEquals(BackupException.Reason.NOT_A_BACKUP, reason { open(file) })
    }
}
