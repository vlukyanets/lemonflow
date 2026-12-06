package io.github.vlukyanets.lemonflow.ui.attach

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.text.format.Formatter
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.AttachmentRepository
import io.github.vlukyanets.lemonflow.data.db.AttachmentEntity
import io.github.vlukyanets.lemonflow.domain.attach.AttachmentKind
import io.github.vlukyanets.lemonflow.domain.attach.Attachments
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.appContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Loading, gone (deleted meanwhile), or the attachment. */
private sealed interface Viewed {
    data object Loading : Viewed
    data object Gone : Viewed
    data class Shown(val attachment: AttachmentEntity) : Viewed
}

/**
 * One attachment (spec: Attachments): pictures, videos, PDFs, texts and links shown here; any
 * file can also be opened in another app or shared, read from the app's copy or where it is on the phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentViewerScreen(id: String, onBack: () -> Unit) {
    val app = appContainer()
    val context = LocalContext.current
    val viewed by remember(id) { app.attachments.observe(id).map { it?.let(Viewed::Shown) ?: Viewed.Gone } }
        .collectAsStateWithLifecycle(Viewed.Loading)
    val attachment = (viewed as? Viewed.Shown)?.attachment
    val present by produceState<Boolean?>(null, attachment?.uri) {
        value = attachment?.let { app.attachments.isReadable(it) }
    }
    var editing by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    if (viewed == Viewed.Gone) {
        // Deleted here or from the library: nothing left to show.
        DisposableEffect(Unit) {
            onBack()
            onDispose {}
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(attachment?.name.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.navigate_back), onBack) },
                actions = {
                    val a = attachment ?: return@TopAppBar
                    when {
                        !a.isFile -> {
                            if (a.kind == AttachmentKind.LINK) {
                                IconAction(R.drawable.ic_content_copy, stringResource(R.string.copy_link), { copy(context, a.text.orEmpty()) })
                            }
                            IconAction(R.drawable.ic_share, stringResource(R.string.share), { share(context, a) })
                            IconAction(R.drawable.ic_edit, stringResource(R.string.edit), { editing = true })
                        }
                        present == true -> {
                            IconAction(R.drawable.ic_open_in_new, stringResource(R.string.open_in_app), { openElsewhere(context, a) })
                            IconAction(R.drawable.ic_share, stringResource(R.string.share), { share(context, a) })
                        }
                    }
                    IconAction(R.drawable.ic_delete, stringResource(R.string.delete), { deleting = true })
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            val a = attachment
            when {
                a == null || present == null -> Unit
                present == false -> Message(stringResource(R.string.attachment_unavailable))
                a.kind == AttachmentKind.TEXT -> SelectionContainer(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                    LinkedText(a.text.orEmpty())
                }
                a.kind == AttachmentKind.LINK -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    Icon(painterResource(R.drawable.ic_link), contentDescription = null, modifier = Modifier.size(48.dp))
                    SelectionContainer {
                        Text(a.text.orEmpty(), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 16.dp))
                    }
                    // A restored backup could hold any text here: only a web address opens.
                    Attachments.linkOf(a.text.orEmpty())?.let { link ->
                        Button(onClick = { openLink(context, link) }) { Text(stringResource(R.string.open_link)) }
                    }
                }
                a.kind == AttachmentKind.IMAGE -> ZoomableImage(app.attachments.contentUri(a), a.name)
                a.kind == AttachmentKind.VIDEO -> VideoPlayer(app.attachments.contentUri(a))
                a.mime == AttachmentRepository.PDF -> PdfPages(app.attachments.contentUri(a))
                else -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    Icon(painterResource(R.drawable.ic_description), contentDescription = null, modifier = Modifier.size(48.dp))
                    Text(a.name, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 16.dp))
                    Text(
                        if (a.size >= 0) Formatter.formatShortFileSize(context, a.size) else "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 16.dp),
                    )
                    Button(onClick = { openElsewhere(context, a) }) { Text(stringResource(R.string.open_in_app)) }
                }
            }
        }
    }

    val a = attachment
    if (editing && a != null) {
        TextAttachmentDialog(a, onDismiss = { editing = false }) { title, text ->
            editing = false
            app.scope.launch { app.attachments.updateText(a.id, title, text) }
        }
    }
    if (deleting && a != null) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.attachment_delete_title)) },
            text = { Text(stringResource(R.string.attachment_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    app.scope.launch { app.attachments.delete(listOf(a.id)) }
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** A text with its web addresses underlined; a tap on one opens it. */
@Composable
private fun LinkedText(text: String) {
    val context = LocalContext.current
    val color = MaterialTheme.colorScheme.primary
    val annotated = remember(text, color) {
        val styles = TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline))
        buildAnnotatedString {
            append(text)
            for (link in Attachments.linksIn(text)) {
                addLink(LinkAnnotation.Url(link.url, styles) { openLink(context, link.url) }, link.start, link.end)
            }
        }
    }
    Text(annotated, style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun Message(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(32.dp),
    )
}

/** Pinch to zoom and drag; a double tap zooms in or back out. */
@Composable
private fun ZoomableImage(uri: Uri, name: String) {
    val context = LocalContext.current
    val image by produceState<Result<ImageBitmap>?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    // Big enough to zoom into, small enough for memory.
                    val scale = MAX_IMAGE_PX.toFloat() / maxOf(info.size.width, info.size.height)
                    if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
                }.asImageBitmap()
            }
        }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val bitmap = image?.getOrNull()
    when {
        image == null -> CircularProgressIndicator()
        bitmap == null -> Message(stringResource(R.string.attachment_cant_show))
        else -> Image(
            bitmap,
            contentDescription = name,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 8f)
                        offset = if (scale == 1f) Offset.Zero else offset + pan
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = {
                        if (scale > 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    })
                }
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
        )
    }
}

/** The system's player view with its controls; pauses when the app goes out of sight. */
@Composable
private fun VideoPlayer(uri: Uri) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val holder = remember { arrayOfNulls<VideoView>(1) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) holder[0]?.pause() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    AndroidView(
        factory = { context ->
            FrameLayout(context).apply {
                setBackgroundColor(AndroidColor.BLACK)
                val video = VideoView(context)
                addView(video, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                val controls = MediaController(context)
                controls.setAnchorView(video)
                video.setMediaController(controls)
                video.setOnPreparedListener { video.start(); controls.show() }
                video.setVideoURI(uri)
                holder[0] = video
            }
        },
        onRelease = {
            holder[0]?.stopPlayback()
            holder[0] = null
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/** The pages of an open PDF, rendered one at a time. */
private class PdfDocument(private val fd: ParcelFileDescriptor) {
    private val renderer = PdfRenderer(fd)
    private val mutex = Mutex()

    /** Width over height of each page. */
    val ratios: List<Float> = (0 until renderer.pageCount).map { i -> renderer.openPage(i).use { it.width.toFloat() / it.height } }

    suspend fun render(index: Int, width: Int): Bitmap = mutex.withLock {
        withContext(Dispatchers.IO) {
            renderer.openPage(index).use { page ->
                val height = (width.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                createBitmap(width, height).also { bitmap ->
                    Canvas(bitmap).drawColor(AndroidColor.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }

    suspend fun close() = mutex.withLock {
        renderer.close()
        fd.close()
    }
}

@Composable
private fun PdfPages(uri: Uri) {
    val context = LocalContext.current
    val app = appContainer()
    val document by produceState<Result<PdfDocument>?>(null, uri) {
        val opened = withContext(Dispatchers.IO) {
            runCatching { PdfDocument(requireNotNull(context.contentResolver.openFileDescriptor(uri, "r"))) }
        }
        value = opened
        // Closed off this composition, after a page still rendering is done.
        awaitDispose { opened.getOrNull()?.let { doc -> app.scope.launch { doc.close() } } }
    }
    val doc = document?.getOrNull()
    when {
        document == null -> CircularProgressIndicator()
        doc == null -> Message(stringResource(R.string.attachment_cant_show))
        else -> BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)) {
            val width = constraints.maxWidth
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(doc.ratios.size) { index ->
                    val page by produceState<ImageBitmap?>(null, index, width) {
                        value = runCatching { doc.render(index, width).asImageBitmap() }.getOrNull()
                    }
                    Box(Modifier.fillMaxWidth().aspectRatio(doc.ratios[index]).background(Color.White)) {
                        page?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize()) }
                    }
                }
            }
        }
    }
}

private const val MAX_IMAGE_PX = 4096

private val WEB_SCHEMES = setOf("http", "https")

/** Opens a file in an app that can show it, passing on read access to this one file only. */
fun openElsewhere(context: Context, attachment: AttachmentEntity) {
    val uri = context.appContainer().attachments.contentUri(attachment)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, attachment.mime ?: "application/octet-stream")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        // Access to the file was lost since it was attached.
        Toast.makeText(context, R.string.attachment_unavailable_short, Toast.LENGTH_SHORT).show()
    }
}

/**
 * Opens a web address in the browser. Only http and https: another scheme (intent:, file:,
 * content:, an app's own) could start something other than a browser.
 */
fun openLink(context: Context, link: String) {
    val uri = link.toUri()
    if (uri.scheme?.lowercase() !in WEB_SCHEMES) return
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, uri)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_SHORT).show()
    }
}

private fun share(context: Context, attachment: AttachmentEntity) {
    val intent = Intent(Intent.ACTION_SEND)
    if (attachment.isFile) {
        val uri = context.appContainer().attachments.contentUri(attachment)
        intent.setType(attachment.mime ?: "application/octet-stream")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri(attachment.name, uri)
    } else {
        intent.setType("text/plain").putExtra(Intent.EXTRA_TEXT, attachment.text.orEmpty())
    }
    try {
        context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: SecurityException) {
        Toast.makeText(context, R.string.attachment_unavailable_short, Toast.LENGTH_SHORT).show()
    }
}

/** Marked sensitive: the system's copy preview and keyboards' clipboard suggestions don't show it. */
private fun copy(context: Context, text: String) {
    val clip = ClipData.newPlainText(null, text)
    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
