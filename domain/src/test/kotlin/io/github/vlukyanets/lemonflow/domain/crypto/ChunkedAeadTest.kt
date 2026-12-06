package io.github.vlukyanets.lemonflow.domain.crypto

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ChunkedAeadTest {
    private val chunk = ChunkedAead.CHUNK
    private val key = Random(1).nextBytes(32)
    private val aad = "header".toByteArray()
    private val aead = ChunkedAead(key, aad)
    private val sizes = listOf(0, 1, chunk - 1, chunk, chunk + 1, 3 * chunk, 3 * chunk + 17)

    private fun seal(plain: ByteArray, writes: Int = 7): ByteArray {
        val out = ByteArrayOutputStream()
        aead.encrypting(out).use { stream ->
            // Uneven writes, to cross chunk borders mid-write.
            var at = 0
            val step = maxOf(1, plain.size / writes + 3)
            while (at < plain.size) {
                val n = minOf(step, plain.size - at)
                stream.write(plain, at, n)
                at += n
            }
        }
        return out.toByteArray()
    }

    private fun open(sealed: ByteArray, with: ChunkedAead = aead): ByteArray =
        with.decrypting(ByteArrayInputStream(sealed)).use { it.readBytes() }

    @Test
    fun `streams of any size round-trip`() {
        for (size in sizes) {
            val plain = Random(size).nextBytes(size)
            val sealed = seal(plain)
            assertContentEquals(plain, open(sealed), "size $size")
            assertEquals(size.toLong(), ChunkedAead.plainSize(sealed.size.toLong()), "size $size")
        }
    }

    @Test
    fun `every chunk opens on its own`() {
        val plain = Random(5).nextBytes(3 * chunk + 17)
        val sealed = seal(plain)
        val count = ChunkedAead.chunkCount(sealed.size.toLong())
        assertEquals(4, count)
        val opener = aead.opener()
        val out = ByteArray(chunk)
        for (index in 0 until count) {
            val from = (index * ChunkedAead.SEALED_CHUNK).toInt()
            val part = sealed.copyOfRange(from, minOf(sealed.size, from + ChunkedAead.SEALED_CHUNK))
            val n = opener.open(index, index == count - 1, part, part.size, out)
            assertContentEquals(plain.copyOfRange((index * chunk).toInt(), (index * chunk).toInt() + n), out.copyOf(n))
        }
        // The last chunk doesn't open as a middle one, nor a middle one as the last.
        val last = sealed.copyOfRange((3 * ChunkedAead.SEALED_CHUNK), sealed.size)
        assertFailsWith<ChunkException> { opener.open(3, false, last, last.size, out) }
        val first = sealed.copyOf(ChunkedAead.SEALED_CHUNK)
        assertFailsWith<ChunkException> { opener.open(0, true, first, first.size, out) }
    }

    @Test
    fun `a wrong key, other header, change, swap or cut fails`() {
        val plain = Random(9).nextBytes(2 * chunk + 100)
        val sealed = seal(plain)
        assertFailsWith<ChunkException> { open(sealed, ChunkedAead(Random(2).nextBytes(32), aad)) }
        assertFailsWith<ChunkException> { open(sealed, ChunkedAead(key, "other".toByteArray())) }
        val changed = sealed.copyOf().also { it[chunk + 40] = (it[chunk + 40].toInt() xor 1).toByte() }
        assertFailsWith<ChunkException> { open(changed) }
        val s = ChunkedAead.SEALED_CHUNK
        val swapped = sealed.copyOfRange(s, 2 * s) + sealed.copyOfRange(0, s) + sealed.copyOfRange(2 * s, sealed.size)
        assertFailsWith<ChunkException> { open(swapped) }
        // Dropping the last chunk leaves a full chunk that wasn't sealed as the last.
        assertFailsWith<ChunkException> { open(sealed.copyOf(2 * s)) }
        assertFailsWith<ChunkException> { open(sealed.copyOf(2 * s + 5)) }
    }

    @Test
    fun `sizes no stream can have are told`() {
        assertEquals(-1, ChunkedAead.chunkCount(0))
        assertEquals(-1, ChunkedAead.chunkCount(15))
        assertEquals(1, ChunkedAead.chunkCount(16))
        assertEquals(-1, ChunkedAead.chunkCount(ChunkedAead.SEALED_CHUNK + 3L))
        assertEquals(-1, ChunkedAead.plainSize(3))
    }
}
