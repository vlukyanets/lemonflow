package io.github.vlukyanets.lemonflow.domain.backup

import io.github.vlukyanets.lemonflow.domain.crypto.ChunkException
import io.github.vlukyanets.lemonflow.domain.crypto.ChunkedAead
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Why a backup file could not be read. */
class BackupException(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        /** Not a LemonFlow backup, or damaged. */
        NOT_A_BACKUP,

        /** The password is wrong, or the file's start was changed (GCM can't tell them apart). */
        WRONG_PASSWORD,

        /** Written by a newer app with a file format this one doesn't know. */
        NEWER_FORMAT,

        /** Written by an app version with another database schema or file format. */
        OTHER_SCHEMA,

        /**
         * Of this schema, but holding values the app can't read: an id that isn't one, a date
         * that doesn't parse, a reference to nothing. The data is left as it was.
         */
        DAMAGED,
    }
}

/**
 * The encrypted backup file (spec: Backup): the payload sealed with [ChunkedAead] under a key
 * derived from the owner's password with PBKDF2-HMAC-SHA256, so a backup with large attachments
 * is written and read as a stream.
 *
 * Layout: "LFBK", format version (1 byte), PBKDF2 iterations (4 bytes, big-endian), salt (16),
 * then the chunks. The header is the chunks' associated data, so a changed iteration count or
 * salt fails like a wrong password.
 */
object BackupFile {
    /**
     * OWASP's figure for PBKDF2-HMAC-SHA256 (Password Storage Cheat Sheet, 2023). Each file keeps
     * its own count in the header, so files written with fewer (310,000 before) still open.
     */
    const val DEFAULT_ITERATIONS = 600_000

    private val MAGIC = "LFBK".toByteArray(Charsets.US_ASCII)
    private const val FORMAT: Byte = 2
    private const val SALT_BYTES = 16
    private const val HEADER_BYTES = 4 + 1 + 4 + SALT_BYTES

    /** A file with a larger count would make opening it hang: treated as not a backup. */
    private const val MAX_ITERATIONS = 5_000_000

    /**
     * Writes the header to [output] and returns the stream to write the payload to; closing it
     * seals the end and closes [output].
     */
    fun sealing(
        output: OutputStream,
        password: CharArray,
        iterations: Int = DEFAULT_ITERATIONS,
        random: SecureRandom = SecureRandom(),
    ): OutputStream {
        require(password.isNotEmpty()) { "Empty password" }
        require(iterations in 1..MAX_ITERATIONS)
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_BYTES).put(MAGIC).put(FORMAT).putInt(iterations).put(salt).array()
        val aead = ChunkedAead(key(password, salt, iterations), header)
        output.write(header)
        return aead.encrypting(output)
    }

    /**
     * Whether a file starting with [head] (at least its first 4 bytes) is a sealed backup.
     * Anything else may be an unencrypted backup (BAK-5): JSON or a ZIP archive, which never
     * start with "LFBK".
     */
    fun isSealed(head: ByteArray): Boolean = head.size >= MAGIC.size && head.copyOf(MAGIC.size).contentEquals(MAGIC)

    /**
     * Reads the header from [input] and returns the payload stream, its first chunk already
     * opened; throws [BackupException]. A chunk that fails later throws [ChunkException]: the
     * file was damaged after its start.
     */
    fun opening(input: InputStream, password: CharArray): InputStream {
        val header = ByteArray(HEADER_BYTES)
        try {
            DataInputStream(input).readFully(header)
        } catch (_: EOFException) {
            throw BackupException(BackupException.Reason.NOT_A_BACKUP)
        }
        if (!isSealed(header)) throw BackupException(BackupException.Reason.NOT_A_BACKUP)
        val buffer = ByteBuffer.wrap(header, MAGIC.size, HEADER_BYTES - MAGIC.size)
        val format = buffer.get()
        if (format > FORMAT) throw BackupException(BackupException.Reason.NEWER_FORMAT)
        // Format 1 held the whole payload in one piece; such files predate attachments.
        if (format != FORMAT) throw BackupException(BackupException.Reason.OTHER_SCHEMA)
        val iterations = buffer.getInt()
        if (iterations !in 1..MAX_ITERATIONS) throw BackupException(BackupException.Reason.NOT_A_BACKUP)
        val salt = ByteArray(SALT_BYTES).also { buffer.get(it) }
        val stream = ChunkedAead(key(password, salt, iterations), header).decrypting(input)
        try {
            stream.prime()
        } catch (e: ChunkException) {
            // No cause: too short to hold a chunk at all, so not a wrong password.
            throw BackupException(if (e.cause == null) BackupException.Reason.NOT_A_BACKUP else BackupException.Reason.WRONG_PASSWORD)
        }
        return stream
    }

    private fun key(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
