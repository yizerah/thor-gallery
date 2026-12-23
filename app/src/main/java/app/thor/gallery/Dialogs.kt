package app.thor.gallery

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.sp
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val Warn = Color(0xFFFFB74D)
private val Danger = Color(0xFFFF6B6B)
private val MenuBg = Color(0xFF2A2A2A)
private val MenuLine = Color(0x26FFFFFF)
private val MenuShape = RoundedCornerShape(16.dp)
private val PillBg = Color(0x26FFFFFF)
private const val MENU_ANIM_MS = 140
private const val LIFT = 1.5f

class MenuItem(val label: String, val icon: ImageVector, val danger: Boolean = false, val onClick: () -> Unit)

/** Tells where this node is, for a [Popover] to open beside it. */
fun Modifier.anchor(onPlaced: (IntRect) -> Unit) = onGloballyPositioned { onPlaced(it.boundsInRoot().roundToIntRect()) }

/**
 * The app's only popup: a panel beside [anchor] (in the root's pixels) with nothing dimmed. [held] redraws the item at
 * [anchor] enlarged by [LIFT], kept on screen, and the panel sits beside that. A tap elsewhere or back closes both.
 */
@Composable
fun Popover(anchor: IntRect, onDismiss: () -> Unit, held: (@Composable () -> Unit)? = null, page: Any = Unit, content: @Composable () -> Unit) {
    BackHandler(onBack = onDismiss)
    val visible = remember(anchor) { MutableTransitionState(false).apply { targetState = true } }
    val grown = remember(anchor) { Animatable(0f) }
    LaunchedEffect(anchor) { grown.animateTo(1f, tween(MENU_ANIM_MS)) }
    var origin by remember { mutableStateOf(IntOffset.Zero) }
    Layout(
        {
            Box(propagateMinConstraints = true) { held?.invoke() }
            AnimatedVisibility(visible, enter = fadeIn(tween(MENU_ANIM_MS)) + scaleIn(tween(MENU_ANIM_MS), initialScale = 0.9f)) {
                Surface(
                    padLayer(page).pointerInput(Unit) { detectTapGestures { } }, shape = MenuShape, color = MenuBg, contentColor = Color.White,
                    shadowElevation = 12.dp, border = BorderStroke(1.dp, MenuLine), content = content,
                )
            }
        },
        Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot().round() }
            .pointerInput(Unit) { detectTapGestures { onDismiss() } },
    ) { (item, panel), constraints ->
        val gap = 8.dp.roundToPx()
        val (width, height) = constraints.maxWidth to constraints.maxHeight
        val at = anchor.translate(-origin)
        val menu = panel.measure(Constraints(maxWidth = width, maxHeight = height - 2 * gap))
        val original = item.measure(Constraints.fixed(at.width, at.height))
        val scale = if (held == null) 1f else
            minOf(LIFT, (width - menu.width - 2f * gap) / at.width, height.toFloat() / at.height).coerceAtLeast(1f)
        val size = IntSize((at.width * scale).roundToInt(), (at.height * scale).roundToInt())
        val left = (at.center.x - size.width / 2).coerceIn(0, max(0, width - size.width))
        val top = (at.center.y - size.height / 2).coerceIn(0, max(0, height - size.height))
        layout(width, height) {
            val end = IntOffset(left + (size.width - at.width) / 2, top + (size.height - at.height) / 2)
            original.placeWithLayer(at.left, at.top) {
                val now = 1 + (scale - 1) * grown.value
                scaleX = now; scaleY = now
                translationX = (end.x - at.left) * grown.value
                translationY = (end.y - at.top) * grown.value
            }
            val right = left + size.width + gap
            val x = if (right + menu.width <= width) right else (left - gap - menu.width).coerceAtLeast(0)
            menu.place(x, top.coerceAtMost(height - menu.height - gap).coerceAtLeast(gap))
        }
    }
}

/** A list of actions for a [Popover], a line between [groups]. */
@Composable
fun MenuPanel(groups: List<List<MenuItem>>, onDismiss: () -> Unit) {
    Column(Modifier.width(200.dp).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
        groups.forEachIndexed { i, group ->
            if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MenuLine)
            group.forEach { item ->
                val tint = if (item.danger) Danger else Color.White
                Row(
                    Modifier.fillMaxWidth().clickable { onDismiss(); item.onClick() }.padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(item.icon, null, Modifier.size(20.dp), tint = tint)
                    Text(item.label, Modifier.padding(start = 14.dp), color = tint, fontSize = 15.sp)
                }
            }
        }
    }
}

@Composable
private fun Panel(width: Dp, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.width(width).padding(16.dp)) {
        if (title != null) Text(title, Modifier.padding(bottom = 10.dp), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        content()
    }
}

@Composable
private fun PillButton(label: String, modifier: Modifier = Modifier, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        label, modifier.clip(CircleShape).background(PillBg).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 20.dp, vertical = 8.dp),
        color = if (!enabled) Color.Gray else if (danger) Danger else Color.White, fontSize = 15.sp, textAlign = TextAlign.Center,
    )
}

@Composable
fun NamePanel(title: String, initial: String, warning: String?, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    Panel(300.dp, title) {
        if (warning != null) Text(warning, color = Warn, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.name)) })
        PillButton(stringResource(R.string.ok), Modifier.fillMaxWidth().padding(top = 12.dp), enabled = name.isNotBlank() && name.trim() != initial) { onDone(name.trim()) }
    }
}

@Composable
fun AlbumPickPanel(title: String, albums: List<Album>, onPick: (Album) -> Unit, onNew: () -> Unit) {
    Panel(260.dp, title) {
        LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 320.dp)) {
            item { Text(stringResource(R.string.new_album_row), Modifier.fillMaxWidth().clickable(onClick = onNew).padding(vertical = 10.dp), fontSize = 16.sp) }
            items(albums, key = { it.key }) { a ->
                Column(Modifier.fillMaxWidth().clickable { onPick(a) }.padding(vertical = 8.dp)) {
                    Text(a.name, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(a.location, fontSize = 12.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
fun AlbumPropsPanel(album: Album) {
    val dir = FileOps.dirOf(LocalContext.current, album.key)?.path ?: album.location
    Panel(280.dp, album.name) {
        SelectionContainer {
            Column {
                Text(stringResource(R.string.path), color = Color.Gray, fontSize = 12.sp)
                Text(dir, Modifier.padding(bottom = 12.dp), fontSize = 14.sp)
                Text(stringResource(R.string.count), color = Color.Gray, fontSize = 12.sp)
                Text("${pluralStringResource(R.plurals.item_count, album.items.size, album.items.size)} · ${formatSize(album.items.sumOf { it.size })}", fontSize = 14.sp)
            }
        }
    }
}

/** What is about to be deleted, and the one button that does it. */
@Composable
fun ConfirmPanel(text: String, confirm: String, onConfirm: () -> Unit) {
    Column(Modifier.width(IntrinsicSize.Max).padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, fontSize = 15.sp)
        PillButton(confirm, Modifier.padding(top = 12.dp), danger = true, onClick = onConfirm)
    }
}

/** Asks before [items] go to the trash, or are erased when [forever]. */
@Composable
fun DeletePanel(items: List<Media>, forever: Boolean, onConfirm: () -> Unit) {
    val one = items.singleOrNull()
    val res = LocalContext.current.resources
    fun pick(photo: Int, video: Int, many: Int) = when {
        one == null -> res.getQuantityString(many, items.size, items.size)
        one.isVideo -> res.getString(video)
        else -> res.getString(photo)
    }
    ConfirmPanel(
        if (forever) pick(R.string.erase_photo_text, R.string.erase_video_text, R.plurals.erase_items_text)
        else res.getQuantityString(R.plurals.trash_text, items.size),
        if (forever) pick(R.string.erase_photo, R.string.erase_video, R.plurals.erase_items)
        else pick(R.string.delete_photo, R.string.delete_video, R.plurals.delete_items),
        onConfirm,
    )
}

/**
 * Picks the cover of [album] from [all] photos, or from those of the album chosen at the top.
 * [onPick] null goes back to the newest photo, or to the icon of an app.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoverPanel(album: Album, all: List<Media>, albums: List<Album>, current: Media?, onPick: (Media?) -> Unit) {
    val filters = (listOf(album) + albums).distinctBy { it.key }.filter { it.items.isNotEmpty() }
    var filter by remember { mutableStateOf<String?>(null) }
    val grid = remember(filter) { LazyGridState() }
    Panel(420.dp, stringResource(R.string.set_cover_title, album.name)) {
        LazyRow(Modifier.padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { FilterChip(filter == null, { filter = null }, { Text(stringResource(R.string.all_photos)) }) }
            items(filters, key = { it.key }) { a -> FilterChip(filter == a.key, { filter = a.key }, { Text(a.name) }) }
        }
        LazyVerticalGrid(
            GridCells.Adaptive(96.dp), Modifier.weight(1f), grid, horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            gridItems(filters.firstOrNull { it.key == filter }?.items ?: all, key = { it.uri.toString() }) { m ->
                Box(
                    Modifier.aspectRatio(1f).clickable { onPick(m) }
                        .then(if (m.uri == current?.uri) Modifier.border(3.dp, MaterialTheme.colorScheme.primary) else Modifier),
                ) { Thumb(m, 256, Modifier.fillMaxSize()) }
            }
        }
        PillButton(stringResource(if (album.key.startsWith(APP_KEY)) R.string.cover_default_app else R.string.cover_default), Modifier.fillMaxWidth().padding(top = 12.dp)) { onPick(null) }
    }
}

/** How much to shrink what is saved: each side by [scale], and down to [fps] frames a second (0 keeps them). */
data class Quality(val scale: Float = 1f, val fps: Int = 0)

/**
 * What an editor is about to write: its size in pixels at full quality, its frame rate (0 for a photo), whether it differs from the source,
 * the file size to expect (null when only saving can tell) and the writing itself. [screen] is the one screen of a
 * two-screen capture it keeps, if so, or [CaptureTag.UNPLACED]. [whole] is true when it keeps the whole frame, at most resized, not cropped or turned.
 */
class Output(
    val width: Int,
    val height: Int,
    val fps: Int,
    val edited: Boolean,
    val screen: String?,
    val whole: Boolean,
    val expect: suspend (Quality) -> String?,
    val write: suspend (File, Quality) -> Boolean,
)

private val SCALES = listOf(1f, 2 / 3f, 4 / 9f)
private val FRAME_RATES = listOf(60, 45, 30, 15)

@Composable
fun SavePanel(output: Output, copyLabel: String, canOverwrite: Boolean, onSave: (overwrite: Boolean, Quality) -> Unit) {
    var quality by remember { mutableStateOf(Quality()) }
    val turn = remember { Mutex() }
    val calculating = stringResource(R.string.calculating)
    val unknown = stringResource(R.string.size_unknown)
    val expected by produceState(calculating, quality) {
        value = calculating
        val size = turn.withLock { runCatching { output.expect(quality) }.onFailure { if (it is CancellationException) throw it }.getOrNull() }
        value = size ?: unknown
    }
    Panel(560.dp, stringResource(R.string.save)) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (output.width > 0 && output.height > 0) Choices(stringResource(R.string.resolution), SCALES.map { s ->
                val width = shrunk(output.width, s)
                val height = shrunk(output.height, s)
                (if (s == 1f) stringResource(R.string.original_size, width, height) else "$width × $height") to quality.copy(scale = s)
            }, quality) { quality = it }
            val lower = FRAME_RATES.filter { it < output.fps }
            if (lower.isNotEmpty()) Choices(stringResource(R.string.frame_rate), (listOf(0) + lower).map { f ->
                (if (f == 0) stringResource(R.string.original_fps, output.fps) else "${f}fps") to quality.copy(fps = f)
            }, quality) { quality = it }
            Text(stringResource(R.string.expected_size, expected), Modifier.padding(top = 8.dp), fontSize = 14.sp)
        }
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (canOverwrite) PillButton(stringResource(R.string.overwrite), Modifier.weight(1f), enabled = output.edited || quality != Quality()) { onSave(true, quality) }
            PillButton(copyLabel, Modifier.weight(1f)) { onSave(false, quality) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Choices(title: String, options: List<Pair<String, Quality>>, chosen: Quality, onPick: (Quality) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.widthIn(min = 56.dp), fontSize = 14.sp)
        options.forEach { (label, q) -> FilterChip(q == chosen, { onPick(q) }, { Text(label) }) }
    }
}

/** A side of [v] pixels saved at [scale]: unchanged at full size, else the even number video encoders want. */
fun shrunk(v: Int, scale: Float) = if (scale == 1f) v else (v * scale / 2).roundToInt().coerceAtLeast(1) * 2
