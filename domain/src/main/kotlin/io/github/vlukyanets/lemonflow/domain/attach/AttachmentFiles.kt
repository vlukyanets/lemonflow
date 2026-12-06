package io.github.vlukyanets.lemonflow.domain.attach

import java.io.File

/**
 * Where the app's copies of attached files live: a folder per attachment, named by its id, under
 * one root. The id comes from the database, and a restored backup is a file from outside, so it
 * is checked before it becomes part of a path: an id like "../.." must never reach a delete.
 */
object AttachmentFiles {
    private val ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /** Whether [id] is an attachment id as the app makes them: a UUID, lower case, with dashes. */
    fun isId(id: String): Boolean = ID.matches(id)

    /** The folder of attachment [id] right under [root]; null when [id] is not an id or would lead elsewhere. */
    fun folder(root: File, id: String): File? {
        if (!isId(id)) return null
        val folder = File(root, id)
        return folder.takeIf { it.canonicalFile.parentFile == root.canonicalFile }
    }
}
