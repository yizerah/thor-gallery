package app.thor.gallery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaCodecInfo
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.RotateLeft
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.ui.PlayerView
import java.io.DataInputStream
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private val PHOTO_FORMATS = mapOf(
    "image/jpeg" to Bitmap.CompressFormat.JPEG,
    "image/png" to Bitmap.CompressFormat.PNG,
    "image/webp" to Bitmap.CompressFormat.WEBP_LOSSLESS,
)
private const val VIDEO_MIME = "video/mp4"
private const val AUDIO_RATE = 192_000L
private const val MIN_VIDEO_RATE = 300_000L
private val EDGE = 32.dp
private val LOUPE_RADIUS = 64.dp
private const val LOUPE_ZOOM = 3f
private const val MAX_EDIT_ZOOM = 8f
private const val PREVIEW_MAX = 4096
private val KEPT_EXIF = listOf(
    ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
    ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
    ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
    ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
    ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
)

/** Files this app can write back: photos in [PHOTO_FORMATS] and MP4 videos, on storage it can reach by path, outside the trash. */
fun editable(m: Media) = m.path != null && m.expiresSec == 0L && (m.mime in PHOTO_FORMATS || m.mime == VIDEO_MIME)

/** Full-screen editor over the viewer; [onSaved] runs after the result is written. */
@Composable
fun Editor(m: Media, onClose: () -> Unit, onSaved: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<Pair<Output, IntRect>?>(null) }
    val moving by produceState(!m.isVideo, m.uri) { value = !m.isVideo && withContext(Dispatchers.IO) { isMoving(ctx, m) } }
    BackHandler { if (!busy) onClose() }

    fun save(overwrite: Boolean, retimed: Boolean, screen: String?, whole: Boolean, make: suspend (File) -> Boolean) = scope.launch {
        busy = true
        val made = File(ctx.cacheDir, "edit." + File(m.path!!).extension)
        val src = File(m.path)
        val written = runCatching { make(made) }.getOrDefault(false) && withContext(Dispatchers.IO) {
            runCatching { CaptureTag.carry(src, made, retimed, screen, whole) }
            FileOps.placeEdit(ctx, src, made, overwrite)
        } != null
        busy = false
        if (written) {
            Toast.makeText(ctx, if (overwrite) R.string.overwritten else R.string.copy_saved, Toast.LENGTH_SHORT).show()
            onSaved()
        } else Toast.makeText(ctx, R.string.save_failed, Toast.LENGTH_SHORT).show()
    }

    val pad = padLayer { busy }
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Box(Modifier.fillMaxSize().background(Color.Black).then(pad)) {
            if (m.isVideo) VideoTrim(m, onClose) { output, at -> ask = output to at } else PhotoEdit(m, onClose) { output, at -> ask = output to at }
            ask?.let { (output, at) ->
                Popover(at, { ask = null }) {
                    SavePanel(output, stringResource(if (moving) R.string.save_still_copy else R.string.save_copy), !moving) { overwrite, q ->
                        ask = null
                        save(overwrite, q.fps > 0, output.screen, output.whole) { output.write(it, q) }
                    }
                }
            }
            if (busy) Box(Modifier.fillMaxSize().pointerInput(Unit) {}, Alignment.Center) {
                Column(Modifier.background(Color(0xE62A2A2A), RoundedCornerShape(16.dp)).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.saving), color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun EditBar(title: String, onClose: () -> Unit, onSave: ((IntRect) -> Unit)?, tools: @Composable () -> Unit) {
    var saveAt by remember { mutableStateOf(IntRect.Zero) }
    Row(
        Modifier.fillMaxWidth().background(Color(0xCC000000)).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.close), tint = Color.White) }
        Text(title, Modifier.weight(1f), color = Color.White, fontSize = 16.sp)
        tools()
        TextButton(onClick = { onSave?.invoke(saveAt) }, Modifier.anchor { saveAt = it }, enabled = onSave != null) { Text(stringResource(R.string.save), fontSize = 16.sp) }
    }
}

private class Grab(val left: Boolean, val top: Boolean, val right: Boolean, val bottom: Boolean, val move: Boolean)

@Composable
private fun PhotoEdit(m: Media, onClose: () -> Unit, onSave: (Output, IntRect) -> Unit) {
    val ctx = LocalContext.current
    val source by produceState<Pair<Bitmap, IntSize>?>(null, m.uri) {
        value = withContext(Dispatchers.IO) { runCatching { decode(ctx, m.uri, PREVIEW_MAX) }.getOrNull() }
    }
    val dual by produceState<DualLayout?>(null, m.uri, m.capture) { value = withContext(Dispatchers.IO) { DualLayout.of(ctx, m) } }
    var turns by remember { mutableStateOf(0) }
    var screen by remember { mutableStateOf<Rect?>(null) }
    val image = remember(source, turns) { source?.let { turned(it.first, turns) } }
    // the file's own pixels after turning, which differ from the preview's for a large photo
    val whole = source?.second?.let { if (turns % 2 == 0) it else IntSize(it.height, it.width) }
    var crop by remember(image) { mutableStateOf(image?.let { screen ?: Rect(0f, 0f, it.width.toFloat(), it.height.toFloat()) } ?: Rect.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    var focus by remember { mutableStateOf<Offset?>(null) }
    var zoom by remember(image) { mutableFloatStateOf(1f) }
    var pan by remember(image) { mutableStateOf(Offset.Zero) }
    val full = image != null && crop == Rect(0f, 0f, image.width.toFloat(), image.height.toFloat())
    val changed = image != null && (turns != 0 || !full)

    Column(Modifier.fillMaxSize()) {
        EditBar(stringResource(R.string.crop_rotate), onClose, if (image != null) ({ at ->
            val bmp = image
            val r = crop
            val t = turns
            val size = whole!!
            val write: suspend (File, Quality) -> Boolean = { out, q ->
                withContext(Dispatchers.IO) {
                    val original = if (bmp.width == size.width) bmp else turned(decode(ctx, m.uri).first, t)
                    val x = original.width / bmp.width.toFloat()
                    val y = original.height / bmp.height.toFloat()
                    writePhoto(m, original, Rect(r.left * x, r.top * y, r.right * x, r.bottom * y), q.scale, out)
                }
            }
            val k = size.height / bmp.height.toFloat()
            // the rows the crop keeps, before turning
            val (from, to) = when (t) {
                1 -> bmp.width - r.right to bmp.width - r.left
                2 -> bmp.height - r.bottom to bmp.height - r.top
                3 -> r.left to r.right
                else -> r.top to r.bottom
            }
            val d = dual
            val screen = if (full) null else if (d == null) CaptureTag.UNPLACED else d.screenOf(from * k, to * k)
            onSave(Output((r.width * size.width / bmp.width).roundToInt(), (r.height * size.height / bmp.height).roundToInt(), 0, changed, screen, !changed, { q ->
                withContext(Dispatchers.IO) {
                    val trial = File.createTempFile("size", null, ctx.cacheDir)
                    try { if (write(trial, q)) formatSize(trial.length()) else null } finally { trial.delete() }
                }
            }, write), at)
        }) else null) {
            dual?.let { d ->
                ScreenButtons(d) { r ->
                    val (preview, size) = source ?: return@ScreenButtons
                    val x = preview.width / size.width.toFloat()
                    val y = preview.height / size.height.toFloat()
                    val s = Rect(r.left * x, r.top * y, r.right * x, r.bottom * y)
                    screen = s; turns = 0; zoom = 1f; pan = Offset.Zero; crop = s
                }
            }
            IconButton({ screen = null; turns = (turns + 3) % 4 }, enabled = source != null) { Icon(Icons.Outlined.RotateLeft, stringResource(R.string.rotate_left), tint = Color.White) }
            IconButton({ screen = null; turns = (turns + 1) % 4 }, enabled = source != null) { Icon(Icons.Outlined.RotateRight, stringResource(R.string.rotate_right), tint = Color.White) }
            IconButton({ screen = null; turns = 0; zoom = 1f; pan = Offset.Zero; image?.let { crop = Rect(0f, 0f, it.width.toFloat(), it.height.toFloat()) } }, enabled = changed || zoom > 1f) {
                Icon(Icons.Outlined.RestartAlt, stringResource(R.string.reset), tint = Color.White)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged { box = it }, Alignment.Center) {
            val bmp = image ?: run { CircularProgressIndicator(); return@Box }
            val margin = with(LocalDensity.current) { EDGE.toPx() }
            val fit = min((box.width - 2 * margin) / bmp.width, (box.height - 2 * margin) / bmp.height)
            val center = Offset(box.width / 2f, box.height / 2f)
            val fitOrigin = Offset((box.width - bmp.width * fit) / 2, (box.height - bmp.height * fit) / 2)
            fun scale() = fit * zoom
            fun origin() = center + (fitOrigin - center) * zoom + pan
            fun shown(r: Rect): Rect {
                val o = origin()
                val s = scale()
                return Rect(o.x + r.left * s, o.y + r.top * s, o.x + r.right * s, o.y + r.bottom * s)
            }
            fun limit(p: Offset, z: Float): Offset {
                val mx = max(0f, (bmp.width * fit * z - (box.width - 2 * margin)) / 2)
                val my = max(0f, (bmp.height * fit * z - (box.height - 2 * margin)) / 2)
                return Offset(p.x.coerceIn(-mx, mx), p.y.coerceIn(-my, my))
            }
            val picture = remember(bmp) { bmp.asImageBitmap() }
            Image(
                picture, null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(EDGE).graphicsLayer {
                    scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y
                },
            )
            Canvas(
                Modifier.fillMaxSize().pointerInput(bmp, fit) {
                    val reach = 28.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val s = shown(crop)
                        val p = down.position
                        val inY = p.y in s.top - reach..s.bottom + reach
                        val inX = p.x in s.left - reach..s.right + reach
                        val g = Grab(
                            left = inY && abs(p.x - s.left) < reach, top = inX && abs(p.y - s.top) < reach,
                            right = inY && abs(p.x - s.right) < reach, bottom = inX && abs(p.y - s.bottom) < reach,
                            move = s.contains(p),
                        )
                        val edge = g.left || g.top || g.right || g.bottom
                        val start = crop
                        val panStart = pan
                        val w = bmp.width.toFloat()
                        val h = bmp.height.toFloat()
                        var pinching = false
                        while (true) {
                            val e = awaitPointerEvent()
                            if (e.changes.none { it.pressed }) break
                            if (e.changes.count { it.pressed } >= 2) {
                                if (!pinching) { pinching = true; crop = start; focus = null }
                                val z = (zoom * e.calculateZoom()).coerceIn(1f, MAX_EDIT_ZOOM)
                                val c = e.calculateCentroid() - center
                                pan = limit(c - (c - pan) * (z / zoom) + e.calculatePan(), z)
                                zoom = z
                                e.changes.forEach { it.consume() }
                                continue
                            }
                            if (pinching) continue
                            val c = e.changes.firstOrNull { it.id == down.id } ?: break
                            c.consume()
                            if (!edge && !g.move) {
                                if (zoom > 1.01f) pan = limit(panStart + (c.position - p), zoom)
                                continue
                            }
                            val d = (c.position - p) / scale()
                            val least = 48.dp.toPx() / scale()
                            crop = if (edge) Rect(
                                if (g.left) (start.left + d.x).coerceAtMost(start.right - least).coerceAtLeast(0f) else start.left,
                                if (g.top) (start.top + d.y).coerceAtMost(start.bottom - least).coerceAtLeast(0f) else start.top,
                                if (g.right) (start.right + d.x).coerceAtLeast(start.left + least).coerceAtMost(w) else start.right,
                                if (g.bottom) (start.bottom + d.y).coerceAtLeast(start.top + least).coerceAtMost(h) else start.bottom,
                            ) else start.translate(
                                d.x.coerceIn(-start.left, w - start.right), d.y.coerceIn(-start.top, h - start.bottom),
                            )
                            if (edge) {
                                val at = (c.position - origin()) / scale()
                                focus = Offset(
                                    if (g.left) crop.left else if (g.right) crop.right else at.x.coerceIn(0f, w),
                                    if (g.top) crop.top else if (g.bottom) crop.bottom else at.y.coerceIn(0f, h),
                                )
                            }
                        }
                        focus = null
                    }
                },
            ) {
                val s = shown(crop)
                val dim = Color(0xAA000000)
                drawRect(dim, Offset.Zero, Size(size.width, s.top))
                drawRect(dim, Offset(0f, s.bottom), Size(size.width, size.height - s.bottom))
                drawRect(dim, Offset(0f, s.top), Size(s.left, s.height))
                drawRect(dim, Offset(s.right, s.top), Size(size.width - s.right, s.height))
                drawRect(Color.White, s.topLeft, s.size, style = Stroke(2.dp.toPx()))
                val k = 6.dp.toPx()
                listOf(s.topLeft, s.topRight, s.bottomLeft, s.bottomRight).forEach { drawCircle(Color.White, k, it) }
                focus?.let { loupe(picture, it, origin() + it * scale(), scale()) }
            }
        }
        Text(
            image?.let { "${(crop.width * whole!!.width / it.width).roundToInt()} × ${(crop.height * whole.height / it.height).roundToInt()}" } ?: "",
            Modifier.align(Alignment.CenterHorizontally).padding(bottom = 12.dp), color = Color(0xFFBBBBBB), fontSize = 13.sp,
        )
    }
}

private const val TOP_HALF = "M6,2h12c1.1,0 2,0.9 2,2v5c0,1.1 -0.9,2 -2,2H6c-1.1,0 -2,-0.9 -2,-2V4C4,2.9 4.9,2 6,2z"
private const val BOTTOM_HALF = "M6,13h12c1.1,0 2,0.9 2,2v5c0,1.1 -0.9,2 -2,2H6c-1.1,0 -2,-0.9 -2,-2v-5C4,13.9 4.9,13 6,13z"
private const val TOP_FRAME = "M18,4v5H6V4H18M18,2H6C4.9,2 4,2.9 4,4v5c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V4C20,2.9 19.1,2 18,2z"
private const val BOTTOM_FRAME = "M18,15v5H6v-5H18M18,13H6c-1.1,0 -2,0.9 -2,2v5c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2v-5C20,13.9 19.1,13 18,13z"

/** The viewer's two-screen icon with one screen filled in. */
private fun screenIcon(name: String, filled: String, framed: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(PathParser().parsePathString(filled).toNodes(), fill = SolidColor(Color.Black))
    .addPath(PathParser().parsePathString(framed).toNodes(), fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd)
    .build()

private val TOP_SCREEN = screenIcon("TopScreen", TOP_HALF, BOTTOM_FRAME)
private val BOTTOM_SCREEN = screenIcon("BottomScreen", BOTTOM_HALF, TOP_FRAME)

/** One tap picks the top or bottom screen's area of a two-screen capture. */
@Composable
private fun ScreenButtons(d: DualLayout, picked: android.graphics.Rect? = null, onPick: (android.graphics.Rect) -> Unit) {
    listOf(Triple(TOP_SCREEN, R.string.top_screen_only, d.top), Triple(BOTTOM_SCREEN, R.string.bottom_screen_only, d.bottom)).forEach { (icon, label, r) ->
        IconButton({ onPick(r) }) { Icon(icon, stringResource(label), tint = if (r == picked) Color(0xFF8AB4F8) else Color.White) }
    }
}

private fun DrawScope.loupe(picture: ImageBitmap, focus: Offset, at: Offset, scale: Float) {
    val r = LOUPE_RADIUS.toPx()
    val gap = 40.dp.toPx()
    val center = Offset(
        at.x.coerceIn(r, size.width - r),
        if (at.y - gap - 2 * r >= 0f) at.y - gap - r else at.y + gap + r,
    )
    val half = r / (scale * LOUPE_ZOOM)
    val k = r / half
    val inside = Rect(focus.x - half, focus.y - half, focus.x + half, focus.y + half)
        .intersect(Rect(0f, 0f, picture.width.toFloat(), picture.height.toFloat()))
    clipPath(Path().apply { addOval(Rect(center, r)) }) {
        drawRect(Color.Black, center - Offset(r, r), Size(2 * r, 2 * r))
        if (inside.width >= 1f && inside.height >= 1f) drawImage(
            picture,
            srcOffset = IntOffset(inside.left.toInt(), inside.top.toInt()),
            srcSize = IntSize(inside.width.toInt(), inside.height.toInt()),
            dstOffset = IntOffset((center.x + (inside.left - focus.x) * k).roundToInt(), (center.y + (inside.top - focus.y) * k).roundToInt()),
            dstSize = IntSize((inside.width.toInt() * k).roundToInt(), (inside.height.toInt() * k).roundToInt()),
        )
        listOf(3.dp.toPx() to Color(0x99000000), 1.dp.toPx() to Color.White).forEach { (w, c) ->
            drawLine(c, center - Offset(r, 0f), center + Offset(r, 0f), w)
            drawLine(c, center - Offset(0f, r), center + Offset(0f, r), w)
        }
    }
    drawCircle(Color.White, r, center, style = Stroke(2.dp.toPx()))
}

/** [uri] decoded upright, at most [limit] pixels on its longer side, with the size the file itself has. */
private fun decode(ctx: Context, uri: Uri, limit: Int = Int.MAX_VALUE): Pair<Bitmap, IntSize> {
    var size = IntSize.Zero
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        size = IntSize(info.size.width, info.size.height)
        val k = limit / max(size.width, size.height).toFloat()
        if (k < 1f) d.setTargetSize((size.width * k).roundToInt(), (size.height * k).roundToInt())
    }
    return bitmap to size
}

private fun turned(b: Bitmap, turns: Int) =
    if (turns == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(90f * turns) }, true)

/** Whether the file is a moving WebP or PNG, which writing it back would flatten into a still. */
private fun isMoving(ctx: Context, m: Media): Boolean = runCatching {
    ctx.contentResolver.openInputStream(m.uri)!!.use { stream ->
        val d = DataInputStream(stream.buffered())
        when (m.mime) {
            "image/webp" -> ByteArray(21).also(d::readFully).let { String(it, 12, 4) == "VP8X" && it[20].toInt() and 2 != 0 }
            "image/png" -> {
                d.readFully(ByteArray(8))
                var found: Boolean? = null
                while (found == null) {
                    val length = d.readInt()
                    when (String(ByteArray(4).also(d::readFully))) {
                        "acTL" -> found = true
                        "IDAT" -> found = false
                        else -> repeat(length + 4) { d.readByte() }
                    }
                }
                found
            }
            else -> false
        }
    }
}.getOrDefault(false)

private fun writePhoto(m: Media, bmp: Bitmap, r: Rect, scale: Float, out: File): Boolean {
    val x = r.left.roundToInt().coerceIn(0, bmp.width - 1)
    val y = r.top.roundToInt().coerceIn(0, bmp.height - 1)
    val cut = Bitmap.createBitmap(bmp, x, y, r.width.roundToInt().coerceIn(1, bmp.width - x), r.height.roundToInt().coerceIn(1, bmp.height - y))
    val sized = if (scale == 1f) cut else Bitmap.createScaledBitmap(cut, shrunk(cut.width, scale), shrunk(cut.height, scale), true)
    if (!out.outputStream().use { sized.compress(PHOTO_FORMATS.getValue(m.mime), 95, it) }) return false
    if (m.mime == "image/jpeg") runCatching {
        val from = ExifInterface(m.path!!)
        val to = ExifInterface(out.path)
        KEPT_EXIF.forEach { tag -> from.getAttribute(tag)?.let { to.setAttribute(tag, it) } }
        to.saveAttributes()
    }
    return true
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoTrim(m: Media, onClose: () -> Unit, onSave: (Output, IntRect) -> Unit) {
    val ctx = LocalContext.current
    val player = remember(m.uri) { ExoPlayer.Builder(ctx).setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF).build().apply { setMediaItem(MediaItem.fromUri(m.uri)); prepare() } }
    val dual by produceState<DualLayout?>(null, m.uri, m.capture) { value = withContext(Dispatchers.IO) { DualLayout.of(ctx, m) } }
    var area by remember { mutableStateOf<android.graphics.Rect?>(null) }
    DisposableEffect(player) { onDispose { player.release() } }
    val length = m.durationMs.coerceAtLeast(1).toFloat()
    var range by remember { mutableStateOf(0f..length) }
    var playing by remember { mutableStateOf(false) }
    var at by remember { mutableStateOf(0L) }
    fun seek(ms: Float) {
        at = ms.toLong()
        player.seekTo(at)
    }
    LaunchedEffect(playing) {
        while (playing) {
            at = player.currentPosition
            if (at >= range.endInclusive || player.playbackState == Player.STATE_ENDED) { player.pause(); playing = false }
            delay(30)
        }
    }
    val fps by produceState(0, m.uri) { value = withContext(Dispatchers.IO) { frameRate(ctx, m.uri) } }

    Column(Modifier.fillMaxSize()) {
        EditBar(stringResource(R.string.trim_video), onClose, if (m.durationMs > 0) ({ at ->
            val s = range.start.toLong()
            val e = range.endInclusive.toLong()
            val a = area
            val rate = if (m.width > 0 && m.size > 0) fps else 0
            val edited = range.start > 0f || range.endInclusive < length || a != null
            player.pause(); playing = false
            val screen = a?.let { dual?.screenOf(it.top.toFloat(), it.bottom.toFloat()) }
            onSave(Output(a?.width() ?: m.width, a?.height() ?: m.height, rate, edited, screen, a == null, { q ->
                when {
                    q != Quality() -> ctx.getString(R.string.size_at_most, formatSize((reducedRate(m, a, q, rate) + AUDIO_RATE) * (e - s) / 8000))
                    a == null -> withContext(Dispatchers.IO) { sampleBytes(ctx, m.uri, s, e) }?.let { ctx.getString(R.string.size_about, formatSize(it)) }
                    else -> null
                }
            }) { out, q -> trimVideo(ctx, m, s, e, a, q, rate, out) }, at)
        }) else null) {
            dual?.let { d -> ScreenButtons(d, area) { r -> area = r.takeIf { it != area } } }
            IconButton({
                if (playing) { player.pause(); playing = false }
                else {
                    if (player.playbackState == Player.STATE_ENDED || player.currentPosition !in range.start.toLong() until range.endInclusive.toLong()) seek(range.start)
                    player.play(); playing = true
                }
            }) { Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, stringResource(if (playing) R.string.stop else R.string.play_selection), tint = Color.White) }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            AndroidView({ PlayerView(it).apply { useController = false; this.player = player } }, Modifier.fillMaxSize())
            val d = dual
            val a = area
            if (d != null && a != null) Canvas(Modifier.aspectRatio(d.width / d.height.toFloat())) {
                val k = size.width / d.width
                val dim = Color(0xAA000000)
                drawRect(dim, Offset.Zero, Size(size.width, a.top * k))
                drawRect(dim, Offset(0f, a.bottom * k), Size(size.width, size.height - a.bottom * k))
                drawRect(dim, Offset(0f, a.top * k), Size(a.left * k, a.height() * k))
                drawRect(dim, Offset(a.right * k, a.top * k), Size(size.width - a.right * k, a.height() * k))
                drawRect(Color.White, Offset(a.left * k, a.top * k), Size(a.width() * k, a.height() * k), style = Stroke(2.dp.toPx()))
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 12.dp)) {
            TrimBar(range, at.toFloat(), length, { v ->
                if (v.start != range.start) seek(v.start) else if (v.endInclusive != range.endInclusive) seek(max(v.start, v.endInclusive - END_PREVIEW_MS))
                player.pause(); playing = false
                range = v
            }, { seek(it.coerceIn(range)) })
            Row(Modifier.fillMaxWidth()) {
                Text(formatDuration(range.start.toLong()), color = Color.White, fontSize = 13.sp)
                Spacer(Modifier.weight(1f))
                Text(stringResource(R.string.trim_status, formatDuration(at), formatDuration((range.endInclusive - range.start).toLong())), color = Color(0xFFBBBBBB), fontSize = 13.sp)
                Spacer(Modifier.width(1.dp).weight(1f))
                Text(formatDuration(range.endInclusive.toLong()), color = Color.White, fontSize = 13.sp)
            }
        }
    }
}

private const val END_PREVIEW_MS = 2000f
private val TRIM_WIDTH = 14.dp
private val TRIM_SIDE = 18.dp
private val TRIM_HEAD = 28.dp
private val TRIM_STEM = 3.dp
private val TRIM_GRAB = 24.dp
private val TRACK_Y = 42.dp
private val PLAY_HANDLE = 10.dp

private enum class Handle { START, END, PLAY }

/**
 * The trim range and the play position on one track. The blue handles stand above it, their flat edge on the cut:
 * a touch on a handle's head trims, anywhere else it moves the play position.
 */
@Composable
private fun TrimBar(
    range: ClosedFloatingPointRange<Float>,
    at: Float,
    length: Float,
    onRange: (ClosedFloatingPointRange<Float>) -> Unit,
    onSeek: (Float) -> Unit,
) {
    val now by rememberUpdatedState(range)
    val trim by rememberUpdatedState(onRange)
    val scrub by rememberUpdatedState(onSeek)
    val blue = MaterialTheme.colorScheme.primary
    val inset = 20.dp
    Canvas(Modifier.fillMaxWidth().height(54.dp).pointerInput(length) {
        val span = size.width - inset.toPx() * 2
        fun x(v: Float) = inset.toPx() + v / length * span
        awaitEachGesture {
            val down = awaitFirstDown()
            val p = down.position.x
            val toStart = abs(p - (x(now.start) - TRIM_WIDTH.toPx() / 2))
            val toEnd = abs(p - (x(now.endInclusive) + TRIM_WIDTH.toPx() / 2))
            val handle = when {
                down.position.y > (TRACK_Y - PLAY_HANDLE).toPx() || min(toStart, toEnd) > TRIM_GRAB.toPx() -> Handle.PLAY
                toStart <= toEnd -> Handle.START
                else -> Handle.END
            }
            val grip = when (handle) {
                Handle.START -> p - x(now.start)
                Handle.END -> p - x(now.endInclusive)
                Handle.PLAY -> 0f
            }
            fun move(to: Float) {
                val v = ((to - grip - inset.toPx()) / span * length).coerceIn(0f, length)
                when (handle) {
                    Handle.START -> trim(min(v, now.endInclusive)..now.endInclusive)
                    Handle.END -> trim(now.start..max(v, now.start))
                    Handle.PLAY -> scrub(v)
                }
            }
            move(p)
            drag(down.id) { move(it.position.x); it.consume() }
        }
    }) {
        val span = size.width - inset.toPx() * 2
        fun x(v: Float) = inset.toPx() + v / length * span
        val y = TRACK_Y.toPx()
        drawLine(Color(0xFF444444), Offset(x(0f), y), Offset(x(length), y), 4.dp.toPx(), StrokeCap.Round)
        drawLine(blue, Offset(x(range.start), y), Offset(x(range.endInclusive), y), 4.dp.toPx())
        trimHandle(x(range.start), -1f, blue)
        trimHandle(x(range.endInclusive), 1f, blue)
        drawCircle(Color.White, PLAY_HANDLE.toPx(), Offset(x(at.coerceIn(range)), y))
    }
}

/** A flag standing on the track at [x]: straight on the cut, its head bulging towards [side] and narrowing to a stem. */
private fun DrawScope.trimHandle(x: Float, side: Float, color: Color) {
    val edge = x + TRIM_WIDTH.toPx() * side
    val stem = x + TRIM_STEM.toPx() * side
    val round = 6.dp.toPx()
    drawPath(Path().apply {
        moveTo(x, 0f)
        lineTo(edge - round * side, 0f)
        quadraticBezierTo(edge, 0f, edge, round)
        lineTo(edge, TRIM_SIDE.toPx())
        lineTo(stem, TRIM_HEAD.toPx())
        lineTo(stem, TRACK_Y.toPx())
        lineTo(x, TRACK_Y.toPx())
        close()
    }, color)
}

/** Video bits a second for a shrunk copy: the source's, scaled by the pixels a second that remain, eased for smaller frames. */
private fun reducedRate(m: Media, area: android.graphics.Rect?, q: Quality, fps: Int): Long {
    val pixels = (area?.let { it.width() * it.height() } ?: (m.width * m.height)) * q.scale * q.scale
    val share = pixels / (m.width * m.height) * (if (q.fps > 0) q.fps / fps.toFloat() else 1f)
    val source = m.size * 8000 / m.durationMs - AUDIO_RATE
    return (source * share.pow(0.75f)).toLong().coerceAtLeast(MIN_VIDEO_RATE)
}

@OptIn(UnstableApi::class)
private suspend fun trimVideo(ctx: Context, m: Media, startMs: Long, endMs: Long, area: android.graphics.Rect?, q: Quality, fps: Int, out: File): Boolean {
    val clip = MediaItem.Builder().setUri(m.uri)
        .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build())
        .build()
    val item = EditedMediaItem.Builder(clip).apply {
        val effects = mutableListOf<Effect>()
        if (area != null) {
            val even = android.graphics.Rect(area.left + area.width() % 2, area.top + area.height() % 2, area.right, area.bottom)
            fun x(v: Int) = v * 2f / m.width - 1
            fun y(v: Int) = 1 - v * 2f / m.height
            effects += Crop(x(even.left), x(even.right), y(even.bottom), y(even.top))
        }
        if (q.scale < 1f) effects += Presentation.createForHeight(shrunk(area?.height() ?: m.height, q.scale))
        if (q.fps > 0) effects += FrameDropEffect.createDefaultFrameDropEffect(q.fps.toFloat())
        setEffects(Effects(listOf(), effects))
    }.build()
    return suspendCancellableCoroutine { cont ->
        val transformer = Transformer.Builder(ctx).experimentalSetTrimOptimizationEnabled(true).setPortraitEncodingEnabled(true)
            .apply {
                if (q != Quality()) setEncoderFactory(
                    DefaultEncoderFactory.Builder(ctx).setRequestedVideoEncoderSettings(
                        VideoEncoderSettings.Builder().setBitrate(reducedRate(m, area, q, fps).toInt()).setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR).build(),
                    ).build(),
                )
            }
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) = cont.resume(true)
                override fun onError(composition: Composition, result: ExportResult, e: ExportException) = cont.resumeWithException(e)
            }).build()
        transformer.start(item, out.path)
        cont.invokeOnCancellation { transformer.cancel() }
    }
}
