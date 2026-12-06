package io.github.vlukyanets.lemonflow.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.vlukyanets.lemonflow.data.db.LemonFlowDatabase
import io.github.vlukyanets.lemonflow.domain.attach.AttachmentFiles
import io.github.vlukyanets.lemonflow.domain.backup.BackupException
import io.github.vlukyanets.lemonflow.domain.backup.BackupFile
import io.github.vlukyanets.lemonflow.domain.crypto.ChunkException
import io.github.vlukyanets.lemonflow.domain.crypto.ChunkedAead
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime

/**
 * Backup to a file and restore from one (spec: Backup). The payload is every table's rows as
 * JSON. An encrypted backup seals it with the owner's password ([BackupFile]); with no password
 * (BAK-5) the file is the JSON as it is. Attached files are not in a backup: they stay on the
 * phone, and the backup keeps where they are. The database key itself never leaves the Keystore.
 * A restore replaces all data in one transaction, and only from a backup with the same schema.
 */
class BackupRepository(private val db: suspend () -> LemonFlowDatabase, private val clock: Clock) {

    /** Writes a backup to [output] and closes it. [password] null: unencrypted (BAK-5). */
    suspend fun export(output: OutputStream, password: CharArray?) = withContext(Dispatchers.IO) {
        val json = dump().toString().toByteArray()
        val target = if (password != null) BackupFile.sealing(output, password) else output
        target.buffered(ChunkedAead.CHUNK).use { it.write(json) }
    }

    /**
     * Replaces all data with the backup's; throws [BackupException], leaving the data as it was.
     * [open] opens the file (it is read once). [password] is needed only for an encrypted file
     * ([BackupFile.isSealed]).
     */
    suspend fun restore(open: () -> InputStream, password: CharArray?) = withContext(Dispatchers.IO) {
        try {
            open().buffered(ChunkedAead.SEALED_CHUNK).use { raw ->
                raw.mark(HEAD)
                val head = raw.readNBytes(HEAD)
                raw.reset()
                val payload = if (BackupFile.isSealed(head)) {
                    if (password == null || password.isEmpty()) throw BackupException(BackupException.Reason.WRONG_PASSWORD)
                    BackupFile.opening(raw, password)
                } else {
                    raw
                }
                load(parse(readCapped(payload)))
            }
        } catch (_: ChunkException) {
            throw BackupException(BackupException.Reason.NOT_A_BACKUP)
        }
    }

    private fun parse(json: ByteArray): JSONObject {
        val root = try {
            JSONObject(String(json))
        } catch (_: JSONException) {
            throw BackupException(BackupException.Reason.NOT_A_BACKUP)
        }
        if (root.optString(KEY_APP) != APP) throw BackupException(BackupException.Reason.NOT_A_BACKUP)
        if (root.optInt(KEY_FORMAT) > FORMAT) throw BackupException(BackupException.Reason.NEWER_FORMAT)
        return root
    }

    /** The JSON is the database's rows: large for a database, but a bigger one isn't a backup. */
    private fun readCapped(input: InputStream): ByteArray {
        val bytes = input.readNBytes(MAX_JSON + 1)
        if (bytes.size > MAX_JSON) throw BackupException(BackupException.Reason.NOT_A_BACKUP)
        return bytes
    }

    private suspend fun dump(): JSONObject {
        val database = db()
        // One transaction: a consistent snapshot even if a notification button writes meanwhile.
        return database.withTransaction {
            val sql = database.openHelper.writableDatabase
            val tables = JSONObject()
            for (table in tableNames(sql)) {
                sql.query("SELECT * FROM `$table`").use { cursor ->
                    val rows = JSONArray()
                    while (cursor.moveToNext()) {
                        rows.put(JSONArray().also { row -> for (i in 0 until cursor.columnCount) row.put(value(cursor, i)) })
                    }
                    tables.put(table, JSONObject().put(KEY_COLUMNS, JSONArray(cursor.columnNames.toList())).put(KEY_ROWS, rows))
                }
            }
            JSONObject()
                .put(KEY_APP, APP)
                .put(KEY_FORMAT, FORMAT)
                .put(KEY_SCHEMA, identityHash(sql))
                .put(KEY_CREATED, clock.millis())
                .put(KEY_TABLES, tables)
        }
    }

    /** BAK-4: only a backup of the same schema restores. */
    private fun checkSchema(root: JSONObject, sql: SupportSQLiteDatabase) {
        val tables = root.optJSONObject(KEY_TABLES) ?: throw BackupException(BackupException.Reason.NOT_A_BACKUP)
        if (root.optString(KEY_SCHEMA) != identityHash(sql) || tables.keys().asSequence().toSet() != tableNames(sql).toSet()) {
            throw BackupException(BackupException.Reason.OTHER_SCHEMA)
        }
    }

    private suspend fun load(root: JSONObject) {
        val database = db()
        database.withTransaction {
            val sql = database.openHelper.writableDatabase
            checkSchema(root, sql)
            val names = tableNames(sql)
            val tables = root.getJSONObject(KEY_TABLES)
            try {
                // Rows go in table by table; references are checked once, at commit.
                sql.execSQL("PRAGMA defer_foreign_keys = ON")
                names.forEach { sql.execSQL("DELETE FROM `$it`") }
                for (name in names) {
                    val table = tables.getJSONObject(name)
                    val columns = table.getJSONArray(KEY_COLUMNS).let { array -> List(array.length()) { array.getString(it) } }
                    // The columns go into the INSERT as names, so the file's must be exactly the
                    // table's own: the schema hash is only a string in the file and proves nothing.
                    val own = columns(sql, name)
                    if (columns.size != own.size || columns.toSet() != own.toSet()) throw BackupException(BackupException.Reason.OTHER_SCHEMA)
                    val rows = table.getJSONArray(KEY_ROWS)
                    for (r in 0 until rows.length()) {
                        val row = rows.getJSONArray(r)
                        if (row.length() != columns.size) throw BackupException(BackupException.Reason.DAMAGED)
                        val values = ContentValues(columns.size)
                        columns.forEachIndexed { c, column -> put(values, column, row.get(c)) }
                        sql.insert(name, SQLiteDatabase.CONFLICT_ABORT, values)
                    }
                }
            } catch (_: JSONException) {
                throw BackupException(BackupException.Reason.NOT_A_BACKUP)
            } catch (_: RuntimeException) {
                // From an insert: a duplicate key, a NULL where none may be. (SQLCipher's
                // exceptions aren't all android.database.SQLException; BackupException isn't caught.)
                throw BackupException(BackupException.Reason.DAMAGED)
            }
            probe(database, sql)
        }
    }

    /** The table's column names, from the database itself. */
    private fun columns(sql: SupportSQLiteDatabase, table: String): List<String> =
        sql.query("PRAGMA table_info(`$table`)").use { cursor ->
            val name = cursor.getColumnIndexOrThrow("name")
            buildList { while (cursor.moveToNext()) add(cursor.getString(name)) }
        }

    /**
     * Reads the restored data back the way the app will, still inside the restore's transaction;
     * throws [BackupException] (DAMAGED), which rolls it all back and leaves the data as it was.
     * Otherwise a value the app can't take (an unknown enum name, a date that doesn't parse, an
     * id that isn't a UUID) would make it fail at every start until a reset. Attachment ids
     * become folder names, so one that isn't an id could reach outside the attachments folder.
     */
    private suspend fun probe(database: LemonFlowDatabase, sql: SupportSQLiteDatabase) {
        // Deferred references are only checked at commit, and a failed commit isn't a clear message.
        sql.query("PRAGMA foreign_key_check").use { if (it.moveToFirst()) throw BackupException(BackupException.Reason.DAMAGED) }
        try {
            val p = database.probeDao()
            p.areas().forEach { uuid(it.id) }
            p.projects().forEach { uuid(it.id) }
            p.items().forEach { item ->
                uuid(item.id)
                item.recurrence()
                item.fixedTime?.let(LocalTime::parse)
                item.fixedEndTime?.let(LocalTime::parse)
                item.scheduledDate?.let(LocalDate::parse)
            }
            p.dayPlans().forEach { plan ->
                uuid(plan.id)
                plan.date()
                plan.boundaries()
            }
            p.plannedItems().forEach { planned ->
                uuid(planned.id)
                planned.fixedTime?.let(LocalTime::parse)
                planned.fixedEndTime?.let(LocalTime::parse)
            }
            p.timeEntries().forEach { entry ->
                entry.toDomain()
                LocalDate.parse(entry.logicalDate)
            }
            p.backgroundRuns().forEach { it.toDomain() }
            p.settings().forEach { settings ->
                LocalTime.parse(settings.dayStart)
                LocalTime.parse(settings.closeTime)
                require(settings.appLockTimeoutSeconds in Settings.LOCK_TIMEOUTS)
            }
            p.attachments().forEach { attachment ->
                require(AttachmentFiles.isId(attachment.id))
                // Only what a file picker hands out: never a file path or another kind of URI.
                attachment.uri?.let { require(it.startsWith("content://")) }
                // "Open in" passes it on as the file's type: a plain type/subtype, nothing more.
                attachment.mime?.let { require(MIME.matches(it)) }
            }
            p.thumbnails()
            p.itemLinks()
            p.projectLinks()
            p.templates().forEach { uuid(it.id) }
            p.templateItems().forEach { row ->
                row.fixedTime?.let(LocalTime::parse)
                row.fixedEndTime?.let(LocalTime::parse)
            }
        } catch (e: BackupException) {
            throw e
        } catch (_: Exception) {
            throw BackupException(BackupException.Reason.DAMAGED)
        }
    }

    private fun tableNames(sql: SupportSQLiteDatabase): List<String> =
        sql.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }.filter { it !in INTERNAL_TABLES }

    /** Room's hash of the schema: equal hashes mean equal tables and columns. */
    private fun identityHash(sql: SupportSQLiteDatabase): String =
        sql.query("SELECT identity_hash FROM room_master_table LIMIT 1").use { if (it.moveToFirst()) it.getString(0) else "" }

    private fun value(cursor: Cursor, index: Int): Any = when (cursor.getType(index)) {
        Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index)
        Cursor.FIELD_TYPE_BLOB -> JSONObject().put(KEY_BLOB, Base64.encodeToString(cursor.getBlob(index), Base64.NO_WRAP))
        else -> cursor.getString(index)
    }

    private fun put(values: ContentValues, column: String, value: Any) {
        when (value) {
            JSONObject.NULL -> values.putNull(column)
            is Int -> values.put(column, value.toLong())
            is Long -> values.put(column, value)
            is Number -> values.put(column, value.toDouble())
            is JSONObject -> values.put(column, Base64.decode(value.getString(KEY_BLOB), Base64.NO_WRAP))
            is Boolean -> values.put(column, if (value) 1L else 0L)
            else -> values.put(column, value.toString())
        }
    }

    private companion object {
        const val APP = "LemonFlow"
        const val FORMAT = 1
        const val KEY_APP = "app"
        const val KEY_FORMAT = "format"
        const val KEY_SCHEMA = "schema"
        const val KEY_CREATED = "createdAt"
        const val KEY_TABLES = "tables"
        const val KEY_COLUMNS = "columns"
        const val KEY_ROWS = "rows"
        const val KEY_BLOB = "blob"
        val INTERNAL_TABLES = setOf("android_metadata", "room_master_table")

        /** A MIME type's name as RFC 6838 allows it, without parameters. */
        val MIME = Regex("^[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,126}/[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,126}$")

        /** Enough to tell a sealed file from JSON. */
        const val HEAD = 4
        const val MAX_JSON = 128 * 1024 * 1024
    }
}
