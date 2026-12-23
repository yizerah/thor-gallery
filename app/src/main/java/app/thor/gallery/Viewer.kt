package app.thor.gallery

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.provider.MediaStore
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Splitscreen
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_SIDE = 4096
const val MAX_ZOOM = 8f
const val DOUBLE_TAP_ZOOM = 2.5f
private const val CLOSE_AT = 0.2f
private const val CLOSE_SPEED = 2000f
private const val DROP_SHRINK = 0.25f
private const val DROP_ANIM_MS = 200
private const val FAST_SPEED = 2f
private const val JUMP_MS = 10_000L
private const val JUMP_HINT_MS = 700L
private const val SEEK_TICK_MS = 100L
private const val SEEK_MIN_STEP_MS = 500f
private const val SEEK_PARTS = 200f
private val CONTROL_BAR = 120.dp

/** Full-screen pager over [items]; [onClose] gets the item that was showing. */
@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
fun Viewer(items: List<Media>, start: Int, prefs: AlbumPrefs, startInfo: Boolean = false, onClose: (Uri) -> Unit) {
    var shown by remember { mutableStateOf(items) }
    val pager = rememberPagerState(initialPage = start) { shown.size }
    var chrome by remember { mutableStateOf(true) }
    var info by remember { mutableStateOf(startInfo) }
    var zoomed by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val current = shown[pager.currentPage.coerceIn(shown.indices)]
    val ctx = LocalContext.current
    val request = rememberMediaRequest()
    var confirmDelete by remember { mutableStateOf<Pair<Media, IntRect>?>(null) }
    var deleteAt by remember { mutableStateOf(IntRect.Zero) }
    val onCloseNow by rememberUpdatedState(onClose)
    fun close() = onCloseNow(shown[pager.currentPage.coerceIn(shown.indices)].uri)
    fun removed(m: Media) {
        if (shown.size == 1) close()
        else { zoomed = false; held = false; shown = shown - m }
    }
    val bottom = remember { (ctx as? Activity)?.let(::BottomScreen) }
    var started by remember { mutableStateOf(true) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val watch = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) started = true
            if (e == Lifecycle.Event.ON_STOP) started = false
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch) }
    }
    val canSplit = bottom?.available == true
    val split = prefs.splitDual && started && !editing && canSplit
    val currentDual by produceState(false, current.uri, current.version, current.capture) { value = withContext(Dispatchers.IO) { DualLayout.of(ctx, current) != null } }
    BackHandler(!editing) { if (info) info = false else close() }
    val deletable = current.uri.authority == MediaStore.AUTHORITY && current.path != null
    val video = remember { VideoPad() }
    Immersive()
    LaunchedEffect(pager.settledPage) { zoomed = false; held = false }
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage + pager.currentPageOffsetFraction }.collect { bottom?.scroll(it) } }
    var height by remember { mutableIntStateOf(1) }
    var drop by remember { mutableFloatStateOf(0f) }
    val dropped = (drop / height).coerceIn(0f, 1f)
    LaunchedEffect(dropped) { bottom?.drop(dropped) }
    val scope = rememberCoroutineScope()
    fun settle(velocity: Float) {
        val dismiss = drop > height * CLOSE_AT || velocity > CLOSE_SPEED
        scope.launch {
            animate(drop, if (dismiss) height.toFloat() else 0f, animationSpec = tween(DROP_ANIM_MS)) { v, _ -> drop = v }
            if (dismiss) close()
        }
    }
    SideEffect {
        bottom?.onDrag = { drop = max(0f, drop + it * height) }
        bottom?.onLetGo = { settle(it * height) }
    }

    OnPad(stick = { video.stick = it }) { e ->
        val code = e.keyCode
        if (code !in DPAD && !KeyEvent.isGamepadButton(code) || code == KeyEvent.KEYCODE_BUTTON_B) return@OnPad false
        if (code !in DPAD && e.repeatCount > 0) return@OnPad true
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> scope.launch {
                val step = if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                pager.animateScrollToPage((pager.targetPage + step).coerceIn(shown.indices))
            }
            KeyEvent.KEYCODE_BUTTON_A -> if (current.isVideo) video.toggle()
            KeyEvent.KEYCODE_BUTTON_X -> if (deletable) confirmDelete = current to deleteAt
            KeyEvent.KEYCODE_BUTTON_Y -> if (currentDual && canSplit) prefs.updateSplitDual(!prefs.splitDual)
            KeyEvent.KEYCODE_BUTTON_START -> info = !info
        }
        true
    }

    Box(Modifier.fillMaxSize().onSizeChanged { height = it.height.coerceAtLeast(1) }.background(Color.Black.copy(alpha = 1f - dropped))) {
        HorizontalPager(
            state = pager, beyondBoundsPageCount = 1,
            modifier = Modifier.fillMaxSize()
                .pointerInput(zoomed, held, editing) { if (!zoomed && !held && !editing) dragDown(onDrag = { drop = max(0f, drop + it) }, onEnd = ::settle) }
                .graphicsLayer {
                    translationY = drop
                    scaleX = 1f - DROP_SHRINK * dropped
                    scaleY = 1f - DROP_SHRINK * dropped
                },
            userScrollEnabled = !zoomed && !editing, key = { shown[it].uri.toString() },
        ) { page ->
            val m = shown[page]
            val active = page == pager.settledPage && !editing
            if (m.isVideo) VideoPage(m, page, active, split, bottom, video, onHeld = { held = it }, onZoom = { zoomed = it }) { chrome = it }
            else ZoomImage(m, page, active, split, bottom, onTap = { chrome = !chrome }, onZoom = { if (active) zoomed = it })
        }
        if (info) key(current.uri) { InfoPanel(current, Modifier.align(Alignment.CenterEnd).alpha(1f - dropped)) }
        AnimatedVisibility(chrome, Modifier.align(Alignment.TopCenter).alpha(1f - dropped), enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = ::close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(current.name, color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (shown.size > 1) Text("${pager.currentPage + 1} / ${shown.size}", color = Color(0xFFBBBBBB), fontSize = 12.sp)
                }
                if (currentDual && canSplit) IconButton(onClick = { prefs.updateSplitDual(!prefs.splitDual) }) {
                    Icon(Icons.Outlined.Splitscreen, stringResource(R.string.split_view), tint = if (prefs.splitDual) MaterialTheme.colorScheme.primary else Color.White)
                }
                if (editable(current)) IconButton(onClick = { editing = true }) { Icon(Icons.Outlined.Edit, stringResource(R.string.edit), tint = Color.White) }
                if (current.uri.scheme != "file") IconButton(onClick = { share(ctx, listOf(current)) }) { Icon(Icons.Filled.Share, stringResource(R.string.share), tint = Color.White) }
                if (deletable) {
                    IconButton(onClick = { confirmDelete = current to deleteAt }, Modifier.anchor { deleteAt = it }) {
                        if (current.expiresSec > 0) Icon(Icons.Outlined.DeleteForever, stringResource(R.string.delete_forever), tint = Color.White)
                        else Icon(Icons.Outlined.Delete, stringResource(R.string.delete), tint = Color.White)
                    }
                }
                IconButton(onClick = { info = !info }) { Icon(Icons.Outlined.Info, stringResource(R.string.details), tint = Color.White) }
            }
        }
        if (editing) Editor(current, onClose = { editing = false }, onSaved = { editing = false; close() })
        confirmDelete?.let { (m, at) ->
            val forever = m.expiresSec > 0
            Popover(at, { confirmDelete = null }) {
                DeletePanel(listOf(m), forever) {
                    confirmDelete = null
                    val uris = listOf(m.uri)
                    val ask = if (forever) MediaStore.createDeleteRequest(ctx.contentResolver, uris) else MediaStore.createTrashRequest(ctx.contentResolver, uris, true)
                    request(ask) {
                        if (!forever) Toast.makeText(ctx, R.string.moved_to_trash, Toast.LENGTH_SHORT).show()
                        removed(m)
                    }
                }
            }
        }
    }
}

/** Follows one finger dragged downward (clearly more down than sideways) before the pages see it; anything else is left alone. */
private suspend fun PointerInputScope.dragDown(onDrag: (Float) -> Unit, onEnd: (Float) -> Unit) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    val speed = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
    var moved = Offset.Zero
    var dragging = false
    while (true) {
        val e = awaitPointerEvent(PointerEventPass.Initial)
        val c = e.changes.firstOrNull { it.id == down.id }
        if (c == null || !c.pressed || e.changes.count { it.pressed } > 1) {
            if (dragging) onEnd(if (c?.pressed == false) speed.calculateVelocity().y else 0f)
            break
        }
        val d = c.position - c.previousPosition
        speed.addPosition(c.uptimeMillis, c.position)
        if (!dragging) {
            moved += d
            if (moved.getDistance() < viewConfiguration.touchSlop) continue
            if (moved.y < abs(moved.x) * 2) break
            dragging = true
        }
        onDrag(d.y)
        e.changes.forEach { it.consume() }
    }
}

@Composable
private fun Immersive() {
    val view = LocalView.current
    DisposableEffect(view) {
        val controller = (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

@Composable
private fun ZoomImage(m: Media, page: Int, active: Boolean, split: Boolean, bottom: BottomScreen?, onTap: () -> Unit, onZoom: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val thumb by produceState(Thumbs.cached(m, 512)?.asImageBitmap(), m.uri) {
        if (value == null) value = Thumbs.get(ctx, m, 512)?.asImageBitmap()
    }
    val dual by produceState<Checked?>(null, m.uri, m.version, m.capture) { value = Checked(withContext(Dispatchers.IO) { DualLayout.of(ctx, m) }) }
    val layout = dual?.layout?.takeIf { split }
    val splitHere = layout != null
    val full by produceState<ImageBitmap?>(null, m.uri, m.version, dual, splitHere) {
        value = null
        if (dual == null) return@produceState
        value = withContext(Dispatchers.IO) { runCatching { decodeFull(ctx, m.uri, layout?.top) }.getOrNull() }
    }
    val below by produceState<BottomPage?>(null, m.uri, m.version, layout) {
        value = if (layout == null) null
        else withContext(Dispatchers.IO) { runCatching { decodeFull(ctx, m.uri, layout.bottom) }.getOrNull() }?.let { BottomPage(it.asAndroidBitmap()) }
    }
    OnBottom(bottom, page, below)
    val image by rememberUpdatedState(full ?: thumb.takeIf { !splitHere })
    var box by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val scope = rememberCoroutineScope()
    var zoomAnim by remember { mutableStateOf<Job?>(null) }
    fun animateZoom(toScale: Float, toOffset: Offset) {
        val fromScale = scale
        val fromOffset = offset
        zoomAnim?.cancel()
        zoomAnim = scope.launch {
            animate(0f, 1f, animationSpec = tween(ZOOM_ANIM_MS)) { t, _ ->
                scale = lerp(fromScale, toScale, t)
                offset = lerp(fromOffset, toOffset, t)
            }
        }
    }
    fun reset() {
        zoomAnim?.cancel()
        scale = 1f
        offset = Offset.Zero
    }
    LaunchedEffect(active) { if (!active) reset() }
    LaunchedEffect(splitHere) { reset() }
    val isZoomed = scale > 1.01f
    LaunchedEffect(isZoomed, active) { if (active) onZoom(isZoomed) }

    fun clamp(o: Offset, s: Float) = image?.let { covering(o, s, box, IntSize(it.width, it.height)) } ?: Offset.Zero

    Box(
        Modifier.fillMaxSize().clipToBounds().onSizeChanged { if (it.width != box.width) reset(); box = it }
            .pointerInput(m.uri) {
                detectTapGestures(onTap = { onTap() }, onDoubleTap = { p ->
                    if (scale > 1.01f) animateZoom(1f, Offset.Zero)
                    else {
                        val c = p - Offset(box.width / 2f, box.height / 2f)
                        animateZoom(DOUBLE_TAP_ZOOM, clamp(c * (1 - DOUBLE_TAP_ZOOM), DOUBLE_TAP_ZOOM))
                    }
                })
            }
            .pointerInput(m.uri) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val e = awaitPointerEvent()
                        val fingers = e.changes.count { it.pressed }
                        if (fingers >= 2 || (fingers == 1 && scale > 1.01f)) {
                            zoomAnim?.cancel()
                            val (s, t) = e.zoomed(scale, offset, box)
                            scale = s
                            offset = if (s <= 1.001f) Offset.Zero else clamp(t, s)
                            e.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (e.changes.any { it.pressed })
                }
            },
    ) {
        image?.let {
            Image(
                it, null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
                },
            )
        }
    }
}

/** [o] limited so a [picture] fitted to [box] and scaled by [s] keeps covering the screen on any axis where it is larger than the screen. */
private fun covering(o: Offset, s: Float, box: IntSize, picture: IntSize): Offset {
    val fit = min(box.width.toFloat() / picture.width, box.height.toFloat() / picture.height)
    val mx = max(0f, (picture.width * fit * s - box.width) / 2)
    val my = max(0f, (picture.height * fit * s - box.height) / 2)
    return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
}

/** [scale] and [offset] after the fingers of this event moved over [box]. */
private fun PointerEvent.zoomed(scale: Float, offset: Offset, box: IntSize): Pair<Float, Offset> {
    val c = calculateCentroid() - Offset(box.width / 2f, box.height / 2f)
    val s = (scale * calculateZoom()).coerceIn(1f, MAX_ZOOM)
    return s to c - (c - offset) * (s / scale) + calculatePan()
}

private fun decodeFull(ctx: Context, uri: Uri, region: Rect? = null): ImageBitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { decoder, info, _ ->
        var crop = region
        val w = info.size.width
        val h = info.size.height
        val longest = max(w, h)
        if (longest > MAX_SIDE) {
            val f = MAX_SIDE.toFloat() / longest
            decoder.setTargetSize((w * f).roundToInt().coerceAtLeast(1), (h * f).roundToInt().coerceAtLeast(1))
            crop = region?.run { Rect((left * f).roundToInt(), (top * f).roundToInt(), (right * f).roundToInt(), (bottom * f).roundToInt()) }
        }
        crop?.let { decoder.crop = it }
    }.asImageBitmap()

@Composable
private fun OnBottom(bottom: BottomScreen?, page: Int, content: BottomPage?) {
    DisposableEffect(bottom, page, content) {
        if (content != null) bottom?.put(page, content)
        onDispose { if (content != null) bottom?.remove(page, content) }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoPage(
    m: Media, page: Int, active: Boolean, split: Boolean, bottom: BottomScreen?, pad: VideoPad,
    onHeld: (Boolean) -> Unit, onZoom: (Boolean) -> Unit, onChrome: (Boolean) -> Unit,
) {
    val ctx = LocalContext.current
    val dual by produceState<Checked?>(null, m.uri, m.version, m.capture) { value = Checked(withContext(Dispatchers.IO) { DualLayout.of(ctx, m) }) }
    val layout = dual?.layout?.takeIf { split }
    val splitHere = layout != null
    val stills by produceState<Pair<Bitmap, Bitmap>?>(null, m.uri, m.version, layout) {
        value = if (layout != null) withContext(Dispatchers.IO) { runCatching { layout.stills(ctx, m.uri) }.getOrNull() } else null
    }
    val top = stills?.first?.asImageBitmap()
    if (!active || dual == null) {
        OnBottom(bottom, page, remember(stills) { stills?.let { BottomPage(it.second) } })
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            if (splitHere) top?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            else Thumb(m, 512, Modifier.fillMaxSize(), ContentScale.Fit, badge = false)
            Icon(Icons.Filled.PlayCircle, null, tint = Color.White, modifier = Modifier.size(72.dp))
        }
    } else {
        val player = remember(m.uri) {
            ExoPlayer.Builder(ctx).setAudioAttributes(AudioAttributes.DEFAULT, true).setHandleAudioBecomingNoisy(true)
                .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF).build().apply {
                setMediaItem(MediaItem.fromUri(m.uri))
                prepare()
                playWhenReady = true
            }
        }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val view = LocalView.current
        DisposableEffect(player, lifecycle) {
            val pauseOnStop = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) player.pause() }
            val listener = object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { view.keepScreenOn = isPlaying }
                override fun onSurfaceSizeChanged(width: Int, height: Int) {
                    if (width != 0 && player.playbackState == Player.STATE_ENDED) player.seekTo(player.currentPosition)
                }
            }
            lifecycle.addObserver(pauseOnStop)
            player.addListener(listener)
            onDispose { lifecycle.removeObserver(pauseOnStop); player.release(); view.keepScreenOn = false }
        }
        val onChromeNow by rememberUpdatedState(onChrome)
        var controlsShown by remember { mutableStateOf(false) }
        val scrub = remember(player) { ScrubPreview(player) }
        var controls by remember { mutableStateOf<PlayerView?>(null) }
        SideEffect { pad.toggle = { Util.handlePlayPauseButtonAction(player) } }
        val seeking = pad.stick != 0f
        LaunchedEffect(player, seeking) {
            if (!seeking) return@LaunchedEffect
            var to = player.currentPosition
            scrub.start(to)
            try {
                while (true) {
                    val length = player.duration.coerceAtLeast(0)
                    val step = max(SEEK_MIN_STEP_MS, length / SEEK_PARTS)
                    to = (to + (pad.stick * abs(pad.stick) * step).toLong()).coerceIn(0, length)
                    scrub.move(to)
                    controls?.showController()
                    delay(SEEK_TICK_MS)
                }
            } finally {
                scrub.stop()
            }
        }
        fun PlayerView.controls() = apply {
            controls = this
            this.player = player
            setShowNextButton(false)
            setShowPreviousButton(false)
            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v -> controlsShown = v == View.VISIBLE; onChromeNow(controlsShown) })
            findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)?.addListener(scrub)
        }
        var fast by remember { mutableStateOf(false) }
        var jump by remember { mutableStateOf<Jump?>(null) }
        LaunchedEffect(jump) { if (jump != null) { delay(JUMP_HINT_MS); jump = null } }
        val barZone = with(LocalDensity.current) { CONTROL_BAR.toPx() }
        var scale by remember(splitHere) { mutableFloatStateOf(1f) }
        var offset by remember(splitHere) { mutableStateOf(Offset.Zero) }
        val isZoomed by remember(splitHere) { derivedStateOf { scale > 1.01f } }
        LaunchedEffect(isZoomed) { onZoom(isZoomed) }
        var width by remember { mutableIntStateOf(0) }
        Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged {
            if (it.width != width) { scale = 1f; offset = Offset.Zero }
            width = it.width
        }.pointerInput(player) {
            var resume = false
            videoGestures(
                skip = { controlsShown && it.y > size.height - barZone },
                onHold = { on ->
                    fast = on
                    onHeld(on)
                    if (on) { resume = !player.playWhenReady; player.setPlaybackSpeed(FAST_SPEED); player.play() }
                    else { player.setPlaybackSpeed(1f); if (resume) player.pause() }
                },
                onJump = { side ->
                    player.seekTo((player.currentPosition + side * JUMP_MS).coerceIn(0, player.duration.coerceAtLeast(0)))
                    jump = Jump(side, (jump?.takeIf { it.side == side }?.count ?: 0) + 1)
                },
            )
        }.pointerInput(player, splitHere) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (controlsShown && down.position.y > size.height - barZone) return@awaitEachGesture
                var moved = Offset.Zero
                do {
                    val e = awaitPointerEvent()
                    moved += e.calculatePan()
                    val fingers = e.changes.count { it.pressed }
                    if (e.changes.none { it.isConsumed } && (fingers >= 2 || (fingers == 1 && isZoomed && moved.getDistance() > viewConfiguration.touchSlop))) {
                        val picture = layout?.top?.let { IntSize(it.width(), it.height()) } ?: controls!!.frame().let { IntSize(it.width, it.height) }
                        val (s, t) = e.zoomed(scale, offset, size)
                        scale = s
                        offset = covering(t, s, size, picture)
                        e.changes.forEach { it.consume() }
                    }
                } while (e.changes.any { it.pressed })
            }
        }) {
        if (splitHere) {
            val renderer = remember(player) { SplitRenderer(layout!!) }
            DisposableEffect(renderer) { onDispose { renderer.release() } }
            DisposableEffect(renderer) {
                player.setVideoSurface(renderer.input)
                onDispose { player.clearVideoSurface(renderer.input) }
            }
            OnBottom(bottom, page, remember(stills, renderer) { stills?.let { BottomPage(it.second, renderer) } })
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }) {
                    top?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                    AndroidView({ regionView(it, renderer, renderer.layout.top) }, Modifier.fillMaxSize())
                }
                AndroidView({ (LayoutInflater.from(it).inflate(R.layout.controls_player, null) as PlayerView).controls() }, Modifier.fillMaxSize(), onRelease = { it.player = null })
            }
        } else AndroidView({ PlayerView(it).controls() }, Modifier.fillMaxSize(), onRelease = { it.player = null }) {
            it.frame().run { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }
        }
            if (fast) Hint(stringResource(R.string.double_speed), Modifier.align(Alignment.TopCenter).padding(top = 72.dp))
            jump?.let { j ->
                Hint(stringResource(if (j.side < 0) R.string.jump_back else R.string.jump_forward, j.count * 10), Modifier.align(if (j.side < 0) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 96.dp))
            }
        }
    }
}

/** The part of the player view that shows the video, without the controls. */
private fun PlayerView.frame() = findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)

/** What the controller drives on the playing video: the left stick's tilt and play or pause. */
private class VideoPad {
    var stick by mutableFloatStateOf(0f)
    var toggle: () -> Unit = {}
}

/** Whether a page's two-screen layout has been looked up, and what it is. */
private class Checked(val layout: DualLayout?)

private class Jump(val side: Int, val count: Int)

@Composable
private fun Hint(text: String, modifier: Modifier) {
    Text(text, color = Color.White, fontSize = 16.sp, modifier = modifier.background(Color(0x99000000), RoundedCornerShape(50)).padding(horizontal = 16.dp, vertical = 8.dp))
}

/**
 * A finger held still → [onHold] true until it lifts; two quick taps in the left or right third → [onJump] -1 or 1 (each further quick tap jumps again).
 * Only the second tap and the held press are kept from the player view, so a single tap still shows its controls.
 */
private suspend fun PointerInputScope.videoGestures(skip: (Offset) -> Boolean, onHold: (Boolean) -> Unit, onJump: (Int) -> Unit) {
    var lastUp = 0L
    var lastSide = 0
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.isConsumed || skip(down.position)) return@awaitEachGesture
        val side = when {
            down.position.x < size.width / 3f -> -1
            down.position.x > size.width * 2 / 3f -> 1
            else -> 0
        }
        val again = side != 0 && side == lastSide && down.uptimeMillis - lastUp < viewConfiguration.doubleTapTimeoutMillis
        if (again) down.consume()
        var upAt = 0L
        val tapped = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                val c = e.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                if (c.isConsumed || e.changes.size > 1 || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) return@withTimeoutOrNull false
                if (!c.pressed) {
                    if (again) c.consume()
                    upAt = c.uptimeMillis
                    return@withTimeoutOrNull true
                }
            }
            @Suppress("UNREACHABLE_CODE") false
        }
        lastUp = 0L
        when (tapped) {
            true -> { if (again) onJump(side); lastUp = upAt; lastSide = side }
            false -> {}
            null -> {
                onHold(true)
                do {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    e.changes.forEach { it.consume() }
                } while (e.changes.any { it.pressed })
                onHold(false)
            }
        }
    }
}

/** Pauses while the seek bar is held and shows the frame under the thumb; plays again on release if it was playing. */
private class ScrubPreview(private val player: Player) : TimeBar.OnScrubListener, Player.Listener {
    private var resume = false
    private var seeking = false
    private var next = C.TIME_UNSET

    init { player.addListener(this) }

    private fun go(position: Long) {
        if (seeking) next = position else { seeking = true; player.seekTo(position) }
    }

    fun start(position: Long) {
        resume = player.playWhenReady
        player.pause()
        go(position)
    }

    fun move(position: Long) = go(position)

    fun stop() {
        next = C.TIME_UNSET
        seeking = false
        if (resume) player.play()
    }

    override fun onScrubStart(timeBar: TimeBar, position: Long) = start(position)

    override fun onScrubMove(timeBar: TimeBar, position: Long) = move(position)

    override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) = stop()

    override fun onRenderedFirstFrame() = settled()

    override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) settled() }

    private fun settled() {
        seeking = false
        if (next != C.TIME_UNSET) { val p = next; next = C.TIME_UNSET; go(p) }
    }
}

@Composable
private fun InfoPanel(m: Media, modifier: Modifier) {
    val ctx = LocalContext.current
    val size by produceState(m.width to m.height, m.uri) {
        if (!m.isVideo && (m.width <= 0 || m.height <= 0)) value = withContext(Dispatchers.IO) { imageBounds(ctx, m) }
    }
    val (w, h) = size
    val fps by produceState(0, m.uri) { if (m.isVideo) value = withContext(Dispatchers.IO) { frameRate(ctx, m.uri) } }
    Column(
        modifier.width(320.dp).fillMaxHeight().background(Color(0xEE161616))
            .verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 72.dp, bottom = 20.dp),
    ) {
        Text(stringResource(R.string.details), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        SelectionContainer {
            Column {
                Field(stringResource(R.string.name), m.name)
                m.path?.let { Field(stringResource(R.string.path), it) }
                if (m.dateMs > 0) Field(stringResource(R.string.date), formatDate(m.dateMs))
                if (m.size > 0) Field(stringResource(R.string.size), formatSize(m.size))
                val recorded = m.capture?.fps ?: 0
                val rate = when {
                    fps <= 0 -> ""
                    recorded > 0 -> " · ${recorded}fps\n" + stringResource(R.string.fps_average, fps)
                    else -> " · ${fps}fps"
                }
                if (w > 0 && h > 0) Field(stringResource(R.string.resolution), "$w × $h$rate")
                if (m.isVideo && m.durationMs > 0) Field(stringResource(R.string.length), formatDuration(m.durationMs))
                Field(stringResource(R.string.format), m.mime)
                m.owner?.let { AppField(stringResource(R.string.saved_by), it) }
                m.capture?.let { c ->
                    val onlyTop = c.only == "top" || "_top" in m.name
                    val onlyBottom = c.only == "bottom" || "_bottom" in m.name
                    if (!onlyBottom) AppField(stringResource(R.string.shot_top), c.top, c.topGame)
                    if (!onlyTop) AppField(stringResource(R.string.shot_bottom), c.bottom, c.bottomGame)
                }
            }
        }
    }
}

@Composable
private fun Field(label: String, content: @Composable () -> Unit) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(label, color = Color(0xFF9A9A9A), fontSize = 12.sp)
        content()
    }
}

@Composable
private fun Value(text: String) = Text(text, color = Color.White, fontSize = 14.sp)

@Composable
private fun Field(label: String, value: String) = Field(label) { Value(value) }

@Composable
private fun AppField(label: String, pkg: String?, game: Game? = null) = Field(label) {
    if (pkg == null) Value(stringResource(R.string.unknown))
    else {
        val icon = Modifier.padding(end = 6.dp).size(20.dp)
        if (game != null) Row {
            AppIcon(pkg, icon.alpha(0f))
            Value(game.title)
        }
        Row {
            AppIcon(pkg, icon)
            Value(appLabel(LocalContext.current, pkg))
        }
    }
}

private fun appLabel(ctx: Context, pkg: String): String = appName(ctx, pkg).let { if (it == pkg) pkg else "$it ($pkg)" }

fun imageBounds(ctx: Context, m: Media): Pair<Int, Int> = runCatching {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(m.uri)?.use { BitmapFactory.decodeStream(it, null, o) }
    o.outWidth to o.outHeight
}.getOrDefault(0 to 0)

fun share(ctx: Context, items: List<Media>) {
    val type = items.map { it.mime }.distinct().singleOrNull() ?: if (items.all { it.isVideo }) "video/*" else if (items.none { it.isVideo }) "image/*" else "*/*"
    val send = if (items.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, items[0].uri)
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(items.map { it.uri }))
    ctx.startActivity(Intent.createChooser(send.setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
}
