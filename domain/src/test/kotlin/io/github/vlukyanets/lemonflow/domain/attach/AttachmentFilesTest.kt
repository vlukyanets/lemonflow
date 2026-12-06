package io.github.vlukyanets.lemonflow.domain.attach

import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AttachmentFilesTest {

    private val root: File = Files.createTempDirectory("attachments").toFile()

    @Test
    fun `an id is a lower-case UUID`() {
        assertTrue(AttachmentFiles.isId(UUID.randomUUID().toString()))
        assertFalse(AttachmentFiles.isId(UUID.randomUUID().toString().uppercase()))
        assertFalse(AttachmentFiles.isId(""))
        assertFalse(AttachmentFiles.isId("not-an-id"))
    }

    @Test
    fun `an id's folder is right under the root`() {
        val id = UUID.randomUUID().toString()

        assertEquals(File(root, id).canonicalFile, AttachmentFiles.folder(root, id)?.canonicalFile)
    }

    @Test
    fun `nothing leads out of the root or onto it`() {
        listOf("..", "../..", "../databases", "a/../..", "/etc", ".", "", "x/y").forEach { id ->
            assertNull(AttachmentFiles.folder(root, id), id)
        }
    }

    @Test
    fun `an id with a path tucked into a UUID's shape is refused`() {
        val id = UUID.randomUUID().toString()

        assertNull(AttachmentFiles.folder(root, "$id/../.."))
        assertNull(AttachmentFiles.folder(root, "../$id"))
    }
}
