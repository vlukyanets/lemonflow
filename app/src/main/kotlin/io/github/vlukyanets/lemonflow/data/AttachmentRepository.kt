package io.github.vlukyanets.lemonflow.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.LruCache
import android.util.Size
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.room.withTransaction
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.db.AttachmentEntity
import io.github.vlukyanets.lemonflow.data.db.AttachmentThumbnailEntity
import io.github.vlukyanets.lemonflow.data.db.AttachmentUse
import io.github.vlukyanets.lemonflow.data.db.ItemAttachmentEntity
import io.github.vlukyanets.lemonflow.data.db.LemonFlowDatabase
import io.github.vlukyanets.lemonflow.data.db.ProjectAttachmentEntity
import io.github.vlukyanets.lemonflow.domain.attach.AttachmentFiles
import io.github.vlukyanets.lemonflow.domain.attach.AttachmentKind
import io.github.vlukyanets.lemonflow.domain.attach.Attachments
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.time.Clock
import java.util.UUID

/** What attachments belong to: a catalog item or a project. */
sealed interface AttachmentOwner {
    val id: String

    data class Item(override val id: String) : AttachmentOwner
    data class Project(override val id: String) : AttachmentOwner
}

/** The items and projects that have attachments, for the paperclip marks. */
/**
 * The paperclips: items and projects with attachments of their own, and those that only see a
 * project's above them (ATT-2), which get a faint one.
 */
data class AttachmentMarks(
    val items: Set<String>,
    val projects: Set<String>,
    val inheritingItems: Set<String> = emptySet(),
    val inheritingProjects: Set<String> = emptySet(),
) {
    fun ofItem(id: String): AttachmentMarkKind? = mark(id in items, id in inheritingItems)
    fun ofProject(id: String): AttachmentMarkKind? = mark(id in projects, id in inheritingProjects)

    private fun mark(own: Boolean, inherited: Boolean) = when {
        own -> AttachmentMarkKind.OWN
        inherited -> AttachmentMarkKind.INHERITED
        else -> null
    }
}

enum class AttachmentMarkKind { OWN, INHERITED }

/** CAT-9: a text or link attachment and the ids of the items and projects it is attached to. */
data class SearchableAttachment(val attachment: AttachmentEntity, val itemIds: List<String>, val projectIds: List<String>)

/**
 * Attachments (spec: Attachments): the library of files, texts and links, and which items and
 * projects they are attached to. A file either stays where it is on the phone or is copied into
 * the app (ATT-3); the same file picked again is the same attachment.
 */
class AttachmentRepository(
    private val context: Context,
    private val db: suspend () -> LemonFlowDatabase,
    private val clock: Clock,
) {
    private suspend fun dao() = db().attachmentDao()

    fun observe(owner: AttachmentOwner): Flow<List<AttachmentEntity>> = flow {
        emitAll(
            when (owner) {
                is AttachmentOwner.Item -> dao().observeOfItem(owner.id)
                is AttachmentOwner.Project -> dao().observeOfProject(owner.id)
            },
        )
    }.retryReads()

    /** The attachments with [ids], in that order (gone ones left out). */
    fun observeByIds(ids: List<String>): Flow<List<AttachmentEntity>> =
        flow { emitAll(dao().observeByIds(ids)) }.retryReads().map { found -> found.associateBy { it.id }.let { byId -> ids.mapNotNull(byId::get) } }

    fun observe(id: String): Flow<AttachmentEntity?> = flow { emitAll(dao().observe(id)) }.retryReads()

    fun observeLibrary(): Flow<List<AttachmentUse>> = flow { emitAll(dao().observeLibrary()) }.retryReads()

    fun observeMarks(): Flow<AttachmentMarks> = flow {
        val dao = dao()
        emitAll(
            combine(dao.observeItemsWithAttachments(), dao.observeProjectsWithAttachments(), dao.observeInheritingAttachments()) { items, projects, inheriting ->
                AttachmentMarks(
                    items = items.toSet(),
                    projects = projects.toSet(),
                    inheritingItems = inheriting.filter { it.startsWith("i:") }.mapTo(HashSet()) { it.substring(2) },
                    inheritingProjects = inheriting.filter { it.startsWith("p:") }.mapTo(HashSet()) { it.substring(2) },
                )
            },
        )
    }.retryReads()

    suspend fun get(id: String): AttachmentEntity? = dao().get(id)

    /** CAT-9: every text and link with the items and projects it is attached to. */
    fun observeSearchable(): Flow<List<SearchableAttachment>> = flow {
        val dao = dao()
        emitAll(
            combine(dao.observeTexts(), dao.observeItemLinks(), dao.observeProjectLinks()) { texts, itemLinks, projectLinks ->
                val items = itemLinks.groupBy({ it.attachmentId }, { it.itemId })
                val projects = projectLinks.groupBy({ it.attachmentId }, { it.projectId })
                texts.map { SearchableAttachment(it, items[it.id].orEmpty(), projects[it.id].orEmpty()) }
            },
        )
    }.retryReads()

    private val resolver: ContentResolver = context.contentResolver

    /** Copies of stored files: a folder per attachment, the file in it under its own name (the name other apps see). */
    private val filesRoot = File(context.filesDir, FILES_DIR)

    /** An attachment's folder; null for an id that isn't one (only a crafted backup could hold such). */
    private fun folder(id: String): File? = AttachmentFiles.folder(filesRoot, id)

    private fun storedFile(attachment: AttachmentEntity): File? = folder(attachment.id)?.let { File(it, safeName(attachment.name)) }

    /**
     * Attaches a picked file and returns its attachment's id (ATT-3). [copy]: the app keeps a copy
     * of its own; otherwise the file stays where it is and the read permission the picker granted is
     * kept past restarts. The same file picked again is the existing attachment, which gets a copy
     * if it had none and one is asked for.
     */
    suspend fun importFile(uri: Uri, copy: Boolean): String = withContext(Dispatchers.IO) {
        val key = uri.toString()
        dao().byUri(key)?.let { existing ->
            if (copy && !existing.stored) {
                val size = copyIn(uri, existing.id, existing.name)
                dao().update(existing.copy(stored = true, size = size))
                releaseUnused()
            } else if (!existing.stored) {
                keepAccess(uri)
            }
            return@withContext existing.id
        }
        var name: String? = null
        var size = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    if (!c.isNull(0)) name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        val mime = resolver.getType(uri)
        val id = UUID.randomUUID().toString()
        val fileName = name ?: uri.lastPathSegment ?: "file"
        if (copy) size = copyIn(uri, id, fileName) else keepAccess(uri)
        val entity = AttachmentEntity(id, Attachments.kindOf(mime), fileName, null, mime, size, key, clock.millis(), stored = copy)
        val database = db()
        val existing = database.withTransaction {
            val dao = database.attachmentDao()
            // Picked twice at once: the first one in wins.
            dao.byUri(key)?.id ?: run {
                dao.insert(entity)
                null
            }
        }
        if (existing != null) {
            folder(id)?.deleteRecursively()
            return@withContext existing
        }
        runCatching { thumbnail(uri, mime) }.getOrNull()?.let { dao().upsertThumbnail(AttachmentThumbnailEntity(id, it)) }
        id
    }

    /** Pickers this app uses grant permissions that can be kept; without one the file still opens until the phone restarts. */
    private fun keepAccess(uri: Uri) {
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /** Copies a picked file in, written whole before it takes its place; returns its size. */
    private fun copyIn(uri: Uri, id: String, name: String): Long {
        val temp = File(filesRoot, TEMP_PREFIX + UUID.randomUUID())
        try {
            check(temp.mkdirs())
            val size = requireNotNull(resolver.openInputStream(uri)).use { input ->
                FileOutputStream(File(temp, safeName(name))).use { output ->
                    input.copyTo(output).also { output.fd.sync() }
                }
            }
            val target = checkNotNull(folder(id)) { "Not an attachment id" }
            target.deleteRecursively()
            check(temp.renameTo(target))
            return size
        } finally {
            temp.deleteRecursively()
        }
    }

    /** Where the file is read from: the app's copy (shareable with other apps) or the picked file. */
    fun contentUri(attachment: AttachmentEntity): Uri =
        if (attachment.stored) {
            // No file for a bad id: an empty URI, which opens nowhere (isReadable says false first).
            storedFile(attachment)?.let { FileProvider.getUriForFile(context, "${context.packageName}$FILES_AUTHORITY", it) } ?: Uri.EMPTY
        } else {
            requireNotNull(attachment.uri).toUri()
        }

    /** Whether the file can be read: false once it was deleted or moved, access was lost, or the copy is gone. */
    suspend fun isReadable(attachment: AttachmentEntity): Boolean = withContext(Dispatchers.IO) {
        if (attachment.stored) return@withContext storedFile(attachment)?.isFile == true
        val uri = attachment.uri?.toUri() ?: return@withContext true
        runCatching { resolver.openFileDescriptor(uri, "r")?.close() != null }.getOrDefault(false)
    }

    /** What the copies take on the phone. */
    suspend fun storedBytes(): Long = withContext(Dispatchers.IO) {
        filesRoot.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
    }

    /**
     * Copies no attachment owns go: left by a delete or restore, and, at start-up ([atStart]),
     * half-written ones of an interrupted copy.
     */
    private suspend fun sweepCopies(atStart: Boolean) {
        val keep = dao().storedIds().toSet()
        withContext(Dispatchers.IO) {
            filesRoot.listFiles()?.forEach { file ->
                val inFlight = file.name.startsWith(TEMP_PREFIX)
                if (if (inFlight) atStart else file.name !in keep) file.deleteRecursively()
            }
        }
    }

    /** At start-up and after a restore: copies and file permissions nothing needs any more. */
    suspend fun tidyUp(atStart: Boolean) {
        sweepCopies(atStart)
        releaseUnused()
    }

    /** A text, or a link when the whole text is one address; [title] may be blank. */
    suspend fun createText(title: String, text: String): String {
        val id = UUID.randomUUID().toString()
        dao().insert(textEntity(id, title, text, clock.millis()))
        return id
    }

    suspend fun updateText(id: String, title: String, text: String) {
        val current = dao().get(id) ?: return
        if (current.isFile) return
        dao().update(textEntity(id, title, text, current.createdMillis))
    }

    private fun textEntity(id: String, title: String, text: String, created: Long): AttachmentEntity {
        val link = Attachments.linkOf(text)
        val name = title.trim().ifEmpty {
            link?.let { runCatching { URI(it).host }.getOrNull() } ?: Attachments.titleOf(text)
        }
        val kind = if (link != null) AttachmentKind.LINK else AttachmentKind.TEXT
        return AttachmentEntity(id, kind, name, link ?: text.trim(), null, 0, null, created)
    }

    suspend fun links(owner: AttachmentOwner): List<String> = when (owner) {
        is AttachmentOwner.Item -> dao().itemLinks(owner.id)
        is AttachmentOwner.Project -> dao().projectLinks(owner.id)
    }

    /** Makes [ids], in this order, the owner's attachments; ids deleted meanwhile are left out. */
    suspend fun setLinks(owner: AttachmentOwner, ids: List<String>) {
        val database = db()
        database.withTransaction {
            val dao = database.attachmentDao()
            val existing = dao.existingIds(ids.distinct()).toSet()
            val unique = ids.distinct().filter { it in existing }
            when (owner) {
                is AttachmentOwner.Item -> {
                    dao.clearItemLinks(owner.id)
                    dao.insertItemLinks(unique.mapIndexed { i, id -> ItemAttachmentEntity(owner.id, id, i) })
                }
                is AttachmentOwner.Project -> {
                    dao.clearProjectLinks(owner.id)
                    dao.insertProjectLinks(unique.mapIndexed { i, id -> ProjectAttachmentEntity(owner.id, id, i) })
                }
            }
        }
    }

    suspend fun attach(owner: AttachmentOwner, ids: List<String>) {
        val database = db()
        database.withTransaction { setLinks(owner, links(owner) + ids) }
    }

    suspend fun detach(owner: AttachmentOwner, id: String) {
        val database = db()
        database.withTransaction { setLinks(owner, links(owner) - id) }
    }

    /**
     * Deletes attachments everywhere, with their links, thumbnails and the app's copies. Files on
     * the phone stay; only the app's access to them is given up.
     */
    suspend fun delete(ids: List<String>) {
        if (ids.isEmpty()) return
        dao().delete(ids)
        ids.forEach(thumbnails::remove)
        withContext(Dispatchers.IO) { ids.forEach { folder(it)?.deleteRecursively() } }
        releaseUnused()
    }

    /** Cleanup: deletes the attachments nothing uses any more; returns how many. */
    suspend fun deleteUnused(): Int {
        val ids = dao().unused().map { it.id }
        delete(ids)
        return ids.size
    }

    /** Cleanup: deletes every attachment, from all items and projects; returns how many. */
    suspend fun deleteAll(): Int {
        val ids = dao().all().map { it.id }
        delete(ids)
        thumbnails.evictAll()
        return ids.size
    }

    /**
     * Gives up kept file permissions no attachment needs: after a delete, a restore, a file copied
     * in later, or a delete an earlier run didn't finish. The system keeps a limited number of them
     * per app.
     */
    private suspend fun releaseUnused() = withContext(Dispatchers.IO) {
        val needed = dao().linkedUris().toSet()
        for (permission in resolver.persistedUriPermissions) {
            if (permission.uri.toString() !in needed) {
                runCatching { resolver.releasePersistableUriPermission(permission.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        }
    }

    private val thumbnails = LruCache<String, Bitmap>(THUMBNAIL_CACHE)

    /** The attachment's preview, decoded; null when it has none. */
    suspend fun thumbnail(id: String): Bitmap? {
        thumbnails.get(id)?.let { return it }
        val jpeg = dao().thumbnail(id) ?: return null
        val bitmap = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) } ?: return null
        thumbnails.put(id, bitmap)
        return bitmap
    }

    /** A JPEG preview of a picture, video or PDF, made once when picked; lists show it without opening the file. */
    private fun thumbnail(uri: Uri, mime: String?): ByteArray? {
        val size = Size(THUMBNAIL_PX, THUMBNAIL_PX)
        val bitmap = runCatching { resolver.loadThumbnail(uri, size, null) }.getOrNull()
            ?: when (Attachments.kindOf(mime)) {
                AttachmentKind.IMAGE -> ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                    val scale = THUMBNAIL_PX.toFloat() / maxOf(info.size.width, info.size.height)
                    if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                AttachmentKind.VIDEO -> MediaMetadataRetriever().use { retriever ->
                    retriever.setDataSource(context, uri)
                    retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMBNAIL_PX, THUMBNAIL_PX)
                }
                else -> if (mime == PDF) pdfPage(uri) else null
            }
            ?: return null
        val software = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
        val scale = THUMBNAIL_PX.toFloat() / maxOf(software.width, software.height)
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(software, (software.width * scale).toInt().coerceAtLeast(1), (software.height * scale).toInt().coerceAtLeast(1), true)
        } else {
            software
        }
        return ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
    }

    private fun pdfPage(uri: Uri): Bitmap? =
        resolver.openFileDescriptor(uri, "r")?.use { fd ->
            PdfRenderer(fd).use { renderer ->
                if (renderer.pageCount == 0) return null
                renderer.openPage(0).use { page ->
                    val scale = THUMBNAIL_PX.toFloat() / maxOf(page.width, page.height)
                    val bitmap = createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1))
                    // Pages are transparent where nothing is drawn: white like paper.
                    Canvas(bitmap).drawColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }
        }

    companion object {
        const val PDF = "application/pdf"
        private const val THUMBNAIL_PX = 256
        private const val JPEG_QUALITY = 80
        private const val THUMBNAIL_CACHE = 100

        /** Under filesDir; res/xml/attachment_paths.xml shares it through [AttachmentFileProvider]. */
        private const val FILES_DIR = "attachments"
        private const val FILES_AUTHORITY = ".files"
        private const val TEMP_PREFIX = ".tmp-"
        private const val MAX_NAME = 120

        private fun safeName(name: String): String =
            name.replace('/', '_').trim().trimStart('.').ifEmpty { "file" }.take(MAX_NAME)
    }
}

/** Gives other apps read access to one copied file at a time (Open in, Share); nothing else in the app is reachable. */
class AttachmentFileProvider : FileProvider(R.xml.attachment_paths)
