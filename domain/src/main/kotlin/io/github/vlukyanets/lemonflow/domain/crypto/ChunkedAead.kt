package io.github.vlukyanets.lemonflow.domain.crypto

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** A chunk failed to open: a wrong key, or the data was changed, reordered or cut short. */
class ChunkException(val index: Long, cause: Throwable? = null) : IOException("Chunk $index failed to open", cause)

/**
 * Authenticated encryption of a stream in chunks (the STREAM construction): every [CHUNK] bytes
 * are sealed on their own with AES-256-GCM, so a large file never has to be held in memory and
 * any chunk can be opened by itself (seeking in a video). The nonce is the chunk's index plus a
 * flag on the last chunk, so chunks that are reordered, dropped or cut off at the end fail like
 * changed bytes. [aad] (the file's header) is authenticated with every chunk.
 *
 * The nonces start at zero for every stream: a key must seal one stream only.
 *
 * Layout: the chunks back to back, each its ciphertext plus a [TAG]-byte tag. Every chunk but the
 * last holds [CHUNK] bytes; the last holds 0 to [CHUNK] (an empty stream is one empty chunk).
 */
class ChunkedAead(key: ByteArray, private val aad: ByteArray) {
    private val key = SecretKeySpec(key, "AES")

    init {
        require(key.size == KEY_BYTES) { "AES-256 needs a 32-byte key" }
    }

    /** Seals what is written to it into [output]; [OutputStream.close] seals the last chunk and closes [output]. */
    fun encrypting(output: OutputStream): OutputStream = Encrypting(output)

    /** Opens a stream [encrypting] wrote; throws [ChunkException] (an IOException) on a chunk that fails. */
    fun decrypting(input: InputStream): DecryptingStream = DecryptingStream(input)

    /** Opens single chunks, for random access; not thread-safe, one per reader. */
    fun opener(): Opener = Opener()

    inner class Opener internal constructor() {
        private val cipher = Cipher.getInstance(TRANSFORMATION)

        /** Opens chunk [index] of [sealed] (bytes 0 until [length]) into [out]; returns the plain length. */
        fun open(index: Long, last: Boolean, sealed: ByteArray, length: Int, out: ByteArray): Int = try {
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(index, last)))
            cipher.updateAAD(aad)
            cipher.doFinal(sealed, 0, length, out, 0)
        } catch (e: GeneralSecurityException) {
            throw ChunkException(index, e)
        }
    }

    private inner class Encrypting(private val output: OutputStream) : OutputStream() {
        private val cipher = Cipher.getInstance(TRANSFORMATION)
        private val buffer = ByteArray(CHUNK)
        private val sealed = ByteArray(SEALED_CHUNK)
        private var filled = 0
        private var index = 0L
        private var closed = false

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed) throw IOException("Closed")
            var from = off
            var left = len
            while (left > 0) {
                // A full chunk is sealed only once more data comes: until then it may be the last.
                if (filled == CHUNK) seal(last = false)
                val n = minOf(left, CHUNK - filled)
                System.arraycopy(b, from, buffer, filled, n)
                filled += n
                from += n
                left -= n
            }
        }

        private fun seal(last: Boolean) {
            val n = try {
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(index, last)))
                cipher.updateAAD(aad)
                cipher.doFinal(buffer, 0, filled, sealed, 0)
            } catch (e: GeneralSecurityException) {
                throw IOException(e)
            }
            output.write(sealed, 0, n)
            index++
            filled = 0
        }

        /** Only whole chunks can be written out; a partial one waits for more data or [close]. */
        override fun flush() = output.flush()

        override fun close() {
            if (closed) return
            closed = true
            output.use { seal(last = true) }
        }
    }

    inner class DecryptingStream internal constructor(private val input: InputStream) : InputStream() {
        private val cipher = Cipher.getInstance(TRANSFORMATION)
        private var current = ByteArray(SEALED_CHUNK)
        private var next = ByteArray(SEALED_CHUNK)
        private var nextLength = -1
        private val plain = ByteArray(CHUNK)
        private var position = 0
        private var length = 0
        private var index = 0L
        private var finished = false

        /** Opens the first chunk now, so a wrong key shows before anything is read. */
        fun prime() {
            if (index == 0L && !finished) fill()
        }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (position == length) {
                if (finished || !fill()) return -1
            }
            val n = minOf(len, length - position)
            System.arraycopy(plain, position, b, off, n)
            position += n
            return n
        }

        override fun available(): Int = length - position

        /** Opens the next chunk into [plain]; false after the last one. */
        private fun fill(): Boolean {
            if (finished) return false
            val currentLength = if (nextLength < 0) readFully(input, current) else {
                val swap = current
                current = next
                next = swap
                nextLength
            }
            if (currentLength < TAG) throw ChunkException(index)
            // A full chunk is the last one only when nothing follows it.
            nextLength = if (currentLength == SEALED_CHUNK) readFully(input, next) else 0
            val last = nextLength == 0
            length = try {
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(index, last)))
                cipher.updateAAD(aad)
                cipher.doFinal(current, 0, currentLength, plain, 0)
            } catch (e: GeneralSecurityException) {
                throw ChunkException(index, e)
            }
            position = 0
            index++
            finished = last
            return true
        }

        override fun close() = input.close()
    }

    companion object {
        const val CHUNK = 64 * 1024
        const val TAG = 16
        const val SEALED_CHUNK = CHUNK + TAG
        const val KEY_BYTES = 32
        private const val TAG_BITS = TAG * 8
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        /** How many chunks [sealedSize] bytes of chunks hold; -1 if no stream can have that size. */
        fun chunkCount(sealedSize: Long): Long {
            if (sealedSize < TAG) return -1
            val full = sealedSize / SEALED_CHUNK
            val rest = sealedSize % SEALED_CHUNK
            return when {
                rest == 0L -> full
                rest < TAG -> -1
                else -> full + 1
            }
        }

        /** The plain size of a stream of [sealedSize] bytes of chunks; -1 if invalid. */
        fun plainSize(sealedSize: Long): Long {
            val count = chunkCount(sealedSize)
            return if (count < 0) -1 else sealedSize - count * TAG
        }

        private fun nonce(index: Long, last: Boolean): ByteArray =
            ByteBuffer.allocate(12).put(0).put(0).put(0).putLong(index).put(if (last) 1 else 0).array()

        /** Reads until [buffer] is full or the stream ends; returns the bytes read. */
        private fun readFully(input: InputStream, buffer: ByteArray): Int {
            var total = 0
            while (total < buffer.size) {
                val n = input.read(buffer, total, buffer.size - total)
                if (n < 0) break
                total += n
            }
            return total
        }
    }
}
