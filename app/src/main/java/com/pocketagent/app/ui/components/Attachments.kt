package com.pocketagent.app.ui.components

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.pocketagent.app.PocketAgentApp
import com.pocketagent.app.R
import com.pocketagent.app.data.Attachment
import com.pocketagent.app.ui.theme.LocalGlass
import com.pocketagent.app.util.AttachmentMath
import com.pocketagent.app.util.AttachmentQueue
import com.pocketagent.app.util.PendingAttachment
import com.pocketagent.app.util.PrepState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

// ============================================================ composer state

/**
 * Attachments being added in a composer. Each picked/captured item is copied (and downscaled, for images) in the
 * background; [items] carries its PREPARING → READY/FAILED state and progress, which the card draws as a fill.
 */
class ComposerAttachments internal constructor(private val scope: CoroutineScope, private val context: Context) {
    var items by mutableStateOf(listOf<PendingAttachment>())
        private set
    private val jobs = HashMap<String, Job>()
    internal var launchCamera: () -> Unit = {}
    internal var launchPhotos: () -> Unit = {}
    internal var launchFiles: () -> Unit = {}

    val preparing get() = AttachmentQueue.isPreparing(items)
    fun canSend(text: String) = AttachmentQueue.canSend(text, items)
    fun openCamera() = launchCamera()
    fun pickPhotos() = launchPhotos()
    fun pickFiles() = launchFiles()

    /** Starts preparing [uri]; [deleteAfter] (e.g. the camera's temp file) is removed once it has been copied. */
    fun add(uri: Uri, name: String? = null, deleteAfter: File? = null) {
        val key = UUID.randomUUID().toString()
        val guessMime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "application/octet-stream"
        items = AttachmentQueue.add(items, PendingAttachment(key, name ?: "", guessMime))
        var lastReported = 0f
        jobs[key] = scope.launch {
            try {
                if (name == null) {
                    val (n, size) = withContext(Dispatchers.IO) { describe(uri) }
                    items = items.map { if (it.key == key) it.copy(name = n ?: it.name, size = size) else it }
                }
                val att = PocketAgentApp.instance.agent.importAttachment(uri, name) { p ->
                    if (p - lastReported >= 0.03f || p >= 0.99f) {
                        lastReported = p
                        scope.launch(Dispatchers.Main.immediate) { items = AttachmentQueue.progress(items, key, p) }
                    }
                }
                if (items.any { it.key == key }) items = AttachmentQueue.ready(items, key, att)
                else File(att.path).delete()     // removed while preparing
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                items = AttachmentQueue.failed(items, key, e.message ?: e.javaClass.simpleName)
                Toast.makeText(context, context.getString(R.string.attach_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
            } finally {
                jobs.remove(key)
                deleteAfter?.delete()
            }
        }
    }

    /** × on a card: cancels preparation, or deletes the already-copied file (it was never sent). */
    fun remove(key: String) {
        jobs.remove(key)?.cancel()
        items.firstOrNull { it.key == key }?.attachment?.let { a -> scope.launch(Dispatchers.IO) { File(a.path).delete() } }
        items = AttachmentQueue.remove(items, key)
    }

    /** Ready attachments for sending; clears the composer (failed ones are dropped). */
    fun takeReady(): List<Attachment> {
        val out = AttachmentQueue.readyAttachments(items)
        items = emptyList()
        return out
    }

    private fun describe(uri: Uri): Pair<String?, Long> {
        var n: String? = null; var size = -1L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) { n = c.getString(0); if (!c.isNull(1)) size = c.getLong(1) }
            }
        }
        return n to size
    }
}

/** Composer attachments plus the camera / photo picker / file picker launchers that feed them. */
@Composable
fun rememberComposerAttachments(): ComposerAttachments {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ctrl = remember { ComposerAttachments(scope, context.applicationContext) }
    var cameraPath by rememberSaveable { mutableStateOf<String?>(null) }

    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = cameraPath?.let(::File); cameraPath = null
        if (f != null) {
            if (ok && f.length() > 0) ctrl.add(cameraUri(context, f), f.name, deleteAfter = f) else f.delete()
        }
    }
    fun startCamera() {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val f = File(dir, "IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg")
        try { cameraPath = f.path; takePicture.launch(cameraUri(context, f)) }
        catch (e: ActivityNotFoundException) { cameraPath = null; f.delete(); Toast.makeText(context, R.string.camera_unavailable, Toast.LENGTH_LONG).show() }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else Toast.makeText(context, R.string.camera_denied, Toast.LENGTH_LONG).show()
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(8)) { uris -> uris.forEach { ctrl.add(it) } }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris -> uris.forEach { ctrl.add(it) } }

    ctrl.launchCamera = {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) Toast.makeText(context, R.string.camera_unavailable, Toast.LENGTH_LONG).show()
        else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else cameraPermission.launch(Manifest.permission.CAMERA)
    }
    ctrl.launchPhotos = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    ctrl.launchFiles = { files.launch("*/*") }
    return ctrl
}

private fun cameraUri(context: Context, f: File): Uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f)

// ============================================================ + menu

/** The composer's + menu: three outline tiles (Camera, Photo, File) and, in project chats, an @-context row. */
@Composable
fun AttachMenu(expanded: Boolean, onDismiss: () -> Unit, onCamera: () -> Unit, onPhoto: () -> Unit, onFile: () -> Unit, onMention: (() -> Unit)? = null) {
    val g = LocalGlass.current
    DropdownMenu(expanded, onDismiss) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AttachTile(R.drawable.ic_line_camera, stringResource(R.string.attach_camera), g.accent.primary) { onDismiss(); onCamera() }
            AttachTile(R.drawable.ic_line_image, stringResource(R.string.attach_photo), g.accent.secondary) { onDismiss(); onPhoto() }
            AttachTile(R.drawable.ic_line_file, stringResource(R.string.attach_file), g.accent.tertiary) { onDismiss(); onFile() }
        }
        if (onMention != null) {
            HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), thickness = 0.8.dp, color = g.divider)
            DropdownMenuItem(text = { Text(stringResource(R.string.mention_context), style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_line_at), null, Modifier.size(18.dp)) },
                onClick = { onDismiss(); onMention() }, contentPadding = PaddingValues(horizontal = 16.dp))
        }
    }
}

@Composable
private fun AttachTile(icon: Int, label: String, tint: Color, onClick: () -> Unit) {
    Column(Modifier.width(76.dp).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(tint.copy(alpha = 0.14f)).border(1.dp, tint.copy(alpha = 0.28f), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), null, Modifier.size(22.dp), tint = tint)
        }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ============================================================ composer strip

/** Horizontal strip above the composer input: photo thumbnails (no names) and compact file cards, each with ×. */
@Composable
fun ComposerAttachmentStrip(ctrl: ComposerAttachments, modifier: Modifier = Modifier) {
    val items = ctrl.items
    if (items.isEmpty()) return
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        items.forEach { p ->
            key(p.key) {
                if (p.isImage) PhotoThumb(p, onRemove = { ctrl.remove(p.key) })
                else FileCard(p.attachment?.name ?: p.name, p.attachment?.mime ?: p.mime, p.attachment?.size ?: p.size, state = p.state, progress = p.progress,
                    onRemove = { ctrl.remove(p.key) })
            }
        }
    }
}

/** Fill behind a card: grows with [progress] while preparing, then fades out. */
@Composable
private fun ProgressFill(state: PrepState, progress: Float, modifier: Modifier = Modifier) {
    val g = LocalGlass.current
    val p by animateFloatAsState(if (state == PrepState.READY) 1f else progress, tween(250), label = "fill")
    val alpha by animateFloatAsState(if (state == PrepState.PREPARING) 0.32f else 0f, tween(450), label = "fillAlpha")
    if (alpha > 0.01f) Box(modifier.fillMaxHeight().fillMaxWidth(p.coerceIn(0f, 1f)).background(g.accent.primary.copy(alpha = alpha)))
}

@Composable
private fun RemoveBadge(onRemove: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.size(22.dp).clip(CircleShape).background(Color(0xCC111318)).clickable(onClick = onRemove), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_line_close), stringResource(R.string.attach_remove), Modifier.size(12.dp), tint = Color.White)
    }
}

@Composable
private fun PhotoThumb(p: PendingAttachment, onRemove: () -> Unit) {
    val g = LocalGlass.current
    val shape = RoundedCornerShape(14.dp)
    val failed = p.state == PrepState.FAILED
    Box(Modifier.size(64.dp)) {
        Box(Modifier.matchParentSize().clip(shape).background(g.cardStrong)
            .border(1.dp, if (failed) MaterialTheme.colorScheme.error else g.stroke, shape)) {
            ProgressFill(p.state, p.progress)
            val bmp = p.attachment?.path?.let { rememberThumbnail(it, 64.dp) }
            if (bmp != null) Image(bmp, stringResource(R.string.attach_image), contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
            else Icon(painterResource(if (failed) R.drawable.ic_line_alert else R.drawable.ic_line_image), null, Modifier.align(Alignment.Center).size(20.dp),
                tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            if (p.state == PrepState.PREPARING) Text("${(p.progress * 100).toInt()}%", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp))
        }
        RemoveBadge(onRemove, Modifier.align(Alignment.TopEnd).padding(3.dp))
    }
}

fun fileKindIcon(name: String, mime: String): Int = when (AttachmentMath.fileKind(name, mime)) {
    AttachmentMath.FileKind.IMAGE -> R.drawable.ic_line_image
    AttachmentMath.FileKind.PDF, AttachmentMath.FileKind.TEXT -> R.drawable.ic_line_file_text
    AttachmentMath.FileKind.CODE -> R.drawable.ic_line_file_code
    AttachmentMath.FileKind.ARCHIVE -> R.drawable.ic_line_file_archive
    AttachmentMath.FileKind.AUDIO, AttachmentMath.FileKind.VIDEO -> R.drawable.ic_line_file_media
    AttachmentMath.FileKind.OTHER -> R.drawable.ic_line_file
}

/** Compact file card: type icon, name, "EXT · size"; optional × (composer) or click (sent message). */
@Composable
fun FileCard(name: String, mime: String, size: Long, state: PrepState = PrepState.READY, progress: Float = 1f,
             onRemove: (() -> Unit)? = null, onClick: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    val g = LocalGlass.current
    val shape = RoundedCornerShape(14.dp)
    val failed = state == PrepState.FAILED
    val tint = if (failed) MaterialTheme.colorScheme.error else g.accent.primary
    Box(modifier.height(52.dp).widthIn(min = 150.dp, max = 230.dp).clip(shape).background(g.cardStrong)
        .border(1.dp, if (failed) MaterialTheme.colorScheme.error else g.stroke, shape)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        ProgressFill(state, progress)
        Row(Modifier.fillMaxHeight().padding(start = 8.dp, end = if (onRemove != null) 4.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(painterResource(if (failed) R.drawable.ic_line_alert else fileKindIcon(name, mime)), null, Modifier.size(18.dp), tint = tint)
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f, fill = false)) {
                Ltr { Text(name.ifBlank { "…" }, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                val meta = listOfNotNull(AttachmentMath.extLabel(name), if (size > 0) AttachmentMath.formatSize(size) else null,
                    if (state == PrepState.PREPARING) "${(progress * 100).toInt()}%" else null).joinToString(" · ")
                if (meta.isNotEmpty()) Ltr { Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
            }
            if (onRemove != null) { Spacer(Modifier.width(4.dp)); RemoveBadge(onRemove) }
        }
    }
}

// ============================================================ sent message

/** Attachments of a sent user message: photo thumbnails (tap → full-screen viewer) and file cards (tap → open/share). */
@Composable
fun MessageAttachments(atts: List<Attachment>, modifier: Modifier = Modifier) {
    if (atts.isEmpty()) return
    val context = LocalContext.current
    var viewing by remember { mutableStateOf<Attachment?>(null) }
    val images = atts.filter { AttachmentMath.isImage(it.mime) }
    val files = atts.filterNot { AttachmentMath.isImage(it.mime) }
    Column(modifier, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (images.size == 1) {
            val a = images[0]
            val ratio = if (a.width > 0 && a.height > 0) (a.width.toFloat() / a.height).coerceIn(0.5f, 2f) else 1f
            SentImage(a, Modifier.width(if (ratio >= 1f) 220.dp else (220 * ratio).dp.coerceAtLeast(120.dp)).aspectRatio(ratio)) { viewing = a }
        } else if (images.isNotEmpty()) {
            images.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { row.forEach { a -> SentImage(a, Modifier.size(96.dp)) { viewing = a } } }
            }
        }
        files.forEach { a -> FileCard(a.name, a.mime, if (a.size > 0) a.size else File(a.path).length(), onClick = { openAttachment(context, a) }) }
    }
    viewing?.let { a -> ImageViewer(a) { viewing = null } }
}

@Composable
private fun SentImage(a: Attachment, modifier: Modifier, onClick: () -> Unit) {
    val g = LocalGlass.current
    val shape = RoundedCornerShape(16.dp)
    Box(modifier.clip(shape).background(g.cardStrong).border(1.dp, g.stroke, shape).clickable(onClick = onClick)) {
        val bmp = rememberThumbnail(a.path, 220.dp)
        if (bmp != null) Image(bmp, a.name, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        else Icon(painterResource(R.drawable.ic_line_image), null, Modifier.align(Alignment.Center).size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Full-screen photo viewer: pinch to zoom, drag to pan, double-tap to reset; share and close. */
@Composable
fun ImageViewer(a: Attachment, onDismiss: () -> Unit) {
    val context = LocalContext.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val bmp = rememberThumbnail(a.path, 1600.dp, maxPx = 2048)
            if (bmp != null) Image(bmp, a.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 6f)
                        offset = if (scale == 1f) androidx.compose.ui.geometry.Offset.Zero else offset + pan
                    }
                }
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { scale = if (scale > 1f) 1f else 2.5f; offset = androidx.compose.ui.geometry.Offset.Zero }) }
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y })
            else CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                ViewerButton(R.drawable.ic_line_close, stringResource(R.string.close), onDismiss)
                Spacer(Modifier.weight(1f))
                ViewerButton(R.drawable.ic_line_share, stringResource(R.string.share)) { shareAttachment(context, a) }
            }
        }
    }
}

@Composable
private fun ViewerButton(icon: Int, description: String, onClick: () -> Unit) {
    Box(Modifier.size(40.dp).clip(CircleShape).background(Color(0x66FFFFFF)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), description, Modifier.size(20.dp), tint = Color.White)
    }
}

// ============================================================ helpers

private val thumbCache = android.util.LruCache<String, ImageBitmap>(48)

/**
 * Decodes [path] subsampled off the main thread, cached. Thumbnails ([maxPx] null) keep the shorter side ≥ [size]
 * (they are center-cropped); the viewer passes [maxPx] to bound the longest side instead.
 */
@Composable
fun rememberThumbnail(path: String, size: Dp, maxPx: Int? = null): ImageBitmap? {
    val px = maxPx ?: with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(32)
    val cacheKey = "$path@$px"
    val bmp by produceState(thumbCache.get(cacheKey), cacheKey) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, o)
                val s = if (maxPx != null) AttachmentMath.sampleSize(o.outWidth, o.outHeight, maxPx) else AttachmentMath.thumbSampleSize(o.outWidth, o.outHeight, px)
                BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
            }.getOrNull()?.also { thumbCache.put(cacheKey, it) }
        }
    }
    return bmp
}

private fun attachmentUri(context: Context, a: Attachment): Uri? {
    val f = File(a.path)
    if (!f.isFile) { Toast.makeText(context, R.string.file_missing, Toast.LENGTH_SHORT).show(); return null }
    return runCatching { FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f) }.getOrNull()
}

/** Opens a sent file with another app; falls back to the share sheet when nothing can view it. */
fun openAttachment(context: Context, a: Attachment) {
    val uri = attachmentUri(context, a) ?: return
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, a.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try { context.startActivity(view) }
    catch (e: ActivityNotFoundException) {
        Toast.makeText(context, R.string.no_app_to_open, Toast.LENGTH_SHORT).show()
        shareAttachment(context, a)
    }
}

fun shareAttachment(context: Context, a: Attachment) {
    val uri = attachmentUri(context, a) ?: return
    val send = Intent(Intent.ACTION_SEND).setType(a.mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(Intent.createChooser(send, a.name)) }
}
