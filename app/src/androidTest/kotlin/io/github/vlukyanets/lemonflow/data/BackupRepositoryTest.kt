package io.github.vlukyanets.lemonflow.data

import android.net.Uri
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.vlukyanets.lemonflow.data.db.LemonFlowDatabase
import io.github.vlukyanets.lemonflow.data.db.StickyMode
import io.github.vlukyanets.lemonflow.domain.backup.BackupException
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Clock
import java.time.LocalDate
import kotlin.random.Random

/** Backup and restore through Room + SQLCipher: round trips, refusals that change nothing, and attached files. */
@RunWith(AndroidJUnit4::class)
class BackupRepositoryTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LemonFlowDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var catalog: CatalogRepository
    private lateinit var days: DayRepository
    private lateinit var attachments: AttachmentRepository
    private lateinit var backups: BackupRepository
    private val password = "correct horse".toCharArray()

    @Before
    fun setUp() {
        System.loadLibrary("sqlcipher")
        database = Room.inMemoryDatabaseBuilder(context, LemonFlowDatabase::class.java)
            .openHelperFactory(SupportOpenHelperFactory(ByteArray(32) { it.toByte() }))
            .build()
        settings = SettingsRepository { database }
        catalog = CatalogRepository({ database }, settings)
        days = DayRepository({ database }, settings, Clock.systemUTC())
        attachments = AttachmentRepository(context, { database }, Clock.systemUTC())
        backups = BackupRepository({ database }, Clock.systemUTC())
    }

    @After
    fun tearDown() {
        database.close()
        pickedPath.parentFile!!.deleteRecursively()
    }

    private suspend fun export(password: CharArray?): ByteArray =
        ByteArrayOutputStream().also { backups.export(it, password) }.toByteArray()

    private suspend fun restore(file: ByteArray, password: CharArray?) = backups.restore({ ByteArrayInputStream(file) }, password)

    private suspend fun newItem(title: String): String {
        val area = catalog.addArea("Work", 0)
        val project = catalog.addProject("LemonFlow", areaId = area, parentId = null)
        val item = catalog.draftItem(project).copy(title = title, defaultMinutes = 30)
        catalog.saveItem(item)
        return item.id
    }

    /** Where [pickedFile] writes; under the attachments folder only so the app's own provider serves it. */
    private val pickedPath get() = File(context.filesDir, "attachments/picked/picked.bin")

    /** A file the app can read like a picked one: a content URI, as a picker hands out. */
    private fun pickedFile(bytes: ByteArray): Uri {
        pickedPath.parentFile!!.mkdirs()
        pickedPath.writeBytes(bytes)
        return FileProvider.getUriForFile(context, "${context.packageName}.files", pickedPath)
    }

    /** An unencrypted backup with [change] made to its JSON. */
    private suspend fun crafted(change: (JSONObject) -> Unit): ByteArray =
        JSONObject(String(export(null))).also(change).toString().toByteArray()

    /** Sets one value of the backup's attachment rows. */
    private fun JSONObject.attachmentRow(row: Int, column: String, value: Any) {
        val table = getJSONObject("tables").getJSONObject("attachment")
        val columns = table.getJSONArray("columns")
        val index = (0 until columns.length()).first { columns.getString(it) == column }
        table.getJSONArray("rows").getJSONArray(row).put(index, value)
    }

    @Test
    fun restoreBringsBackEveryTableAsItWas() = runBlocking {
        val itemId = newItem("Write spec")
        val today = days.refresh()
        days.addItem(itemId, today)
        settings.update(settings.get().copy(stickyMode = StickyMode.DISMISSIBLE, reminderLeadMinutes = 12))
        val file = export(password)

        // Everything changes after the backup: another item, the plan's item done, settings.
        val laterId = newItem("Later item")
        val planned = plannedItemId(days.observeDay(today).first().rows.single().planned.id)
        days.setDone(planned, true)
        settings.update(settings.get().copy(stickyMode = StickyMode.OFF, reminderLeadMinutes = 0))

        restore(file, password)

        assertEquals("Write spec", catalog.item(itemId)?.title)
        assertNull(catalog.item(laterId))
        assertEquals(PlannedStatus.PLANNED, days.observeDay(today).first().rows.single().planned.status)
        assertEquals(StickyMode.DISMISSIBLE, settings.get().stickyMode)
        assertEquals(12, settings.get().reminderLeadMinutes)
    }

    @Test
    fun aWrongPasswordChangesNothing() = runBlocking {
        val file = export(password)
        val itemId = newItem("Made after the backup")

        val error = assertThrows(BackupException::class.java) { runBlocking { restore(file, "wrong".toCharArray()) } }

        assertEquals(BackupException.Reason.WRONG_PASSWORD, error.reason)
        assertEquals("Made after the backup", catalog.item(itemId)?.title)
    }

    @Test
    fun anUnencryptedBackupIsReadableJsonAndRestoresWithoutAPassword() = runBlocking {
        val itemId = newItem("Write spec")
        val file = export(null)
        catalog.saveItem(catalog.item(itemId)!!.copy(title = "Renamed"))

        assertEquals('{', String(file)[0])
        restore(file, null)

        assertEquals("Write spec", catalog.item(itemId)?.title)
    }

    @Test
    fun anEncryptedBackupNeedsItsPassword() = runBlocking {
        val file = export(password)

        val error = assertThrows(BackupException::class.java) { runBlocking { restore(file, null) } }

        assertEquals(BackupException.Reason.WRONG_PASSWORD, error.reason)
    }

    @Test
    fun anEmptyDatabaseRestoresToEmpty() = runBlocking {
        val file = export(password)
        val itemId = newItem("Made after the backup")
        days.addItem(itemId, LocalDate.now())

        restore(file, password)

        assertNull(catalog.item(itemId))
    }

    @Test
    fun theSameFilePickedTwiceIsOneAttachmentAndNothingIsCopied() = runBlocking {
        val picked = pickedFile(Random(1).nextBytes(200_000))
        val first = attachments.importFile(picked, copy = false)
        val second = attachments.importFile(picked, copy = false)

        assertEquals(first, second)
        val attachment = attachments.get(first)!!
        assertEquals(picked.toString(), attachment.uri)
        assertFalse(attachment.stored)
        assertTrue(attachments.isReadable(attachment))
    }

    @Test
    fun aCopyOutlivesTheOriginalAndGoesWithItsAttachment() = runBlocking {
        val content = Random(4).nextBytes(70_000)
        val picked = pickedFile(content)
        val linked = attachments.importFile(picked, copy = false)
        // Picked again as a copy: the same attachment, now with a copy of its own.
        assertEquals(linked, attachments.importFile(picked, copy = true))
        pickedPath.delete()

        val attachment = attachments.get(linked)!!
        assertTrue(attachment.stored)
        assertTrue(attachments.isReadable(attachment))
        val read = context.contentResolver.openInputStream(attachments.contentUri(attachment))!!.use { it.readBytes() }
        assertArrayEquals(content, read)
        assertEquals(70_000L, attachments.storedBytes())

        attachments.deleteAll()
        assertEquals(0L, attachments.storedBytes())
    }

    @Test
    fun aRestoreBringsBackWhereFilesAreAndTheirLinks() = runBlocking {
        val itemId = newItem("Write spec")
        val picked = pickedFile(Random(2).nextBytes(70_000))
        val id = attachments.importFile(picked, copy = false)
        attachments.setLinks(AttachmentOwner.Item(itemId), listOf(id))
        val file = export(password)
        attachments.deleteAll()

        restore(file, password)

        assertEquals(listOf(id), attachments.links(AttachmentOwner.Item(itemId)))
        assertTrue(attachments.isReadable(attachments.get(id)!!))
    }

    @Test
    fun aFileGoneFromThePhoneIsUnreadable() = runBlocking {
        val picked = pickedFile(Random(3).nextBytes(10))
        val id = attachments.importFile(picked, copy = false)
        pickedPath.delete()

        assertFalse(attachments.isReadable(attachments.get(id)!!))
    }

    @Test
    fun cleanupDeletesOnlyWhatNothingUses() = runBlocking {
        val itemId = newItem("Write spec")
        val used = attachments.createText("", "https://example.com/spec")
        val unused = attachments.createText("", "a note")
        attachments.setLinks(AttachmentOwner.Item(itemId), listOf(used))

        assertEquals(1, attachments.deleteUnused())

        assertTrue(attachments.get(used) != null)
        assertNull(attachments.get(unused))
    }

    /** Restoring [file] fails for [reason] and leaves the data as it was. */
    private suspend fun assertRefused(file: ByteArray, reason: BackupException.Reason) {
        val itemId = newItem("Made after the backup")
        val error = assertThrows(BackupException::class.java) { runBlocking { restore(file, null) } }
        assertEquals(reason, error.reason)
        assertEquals("Made after the backup", catalog.item(itemId)?.title)
    }

    @Test
    fun anAttachmentIdThatIsAPathIsRefused() = runBlocking {
        attachments.createText("", "a note")
        assertRefused(crafted { it.attachmentRow(0, "id", "../../databases") }, BackupException.Reason.DAMAGED)
    }

    @Test
    fun anAttachmentWithAFilePathIsRefused() = runBlocking {
        attachments.createText("", "a note")
        assertRefused(crafted { it.attachmentRow(0, "uri", "file:///data/data/x") }, BackupException.Reason.DAMAGED)
    }

    @Test
    fun aValueTheAppDoesNotKnowIsRefused() = runBlocking {
        attachments.createText("", "a note")
        assertRefused(crafted { it.attachmentRow(0, "kind", "SOMETHING") }, BackupException.Reason.DAMAGED)
    }

    @Test
    fun aColumnTheTableDoesNotHaveIsRefused() = runBlocking {
        attachments.createText("", "a note")
        val file = crafted { root ->
            val table = root.getJSONObject("tables").getJSONObject("attachment")
            table.getJSONArray("columns").put(1, "name) VALUES (1); DROP TABLE item; --")
        }
        assertRefused(file, BackupException.Reason.OTHER_SCHEMA)
    }
}
