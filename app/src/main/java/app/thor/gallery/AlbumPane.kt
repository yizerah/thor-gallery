package app.thor.gallery

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch

val PaneBg = Color(0xFF262626)
private val CellBg = Color(0xFF333333)
private val Dim = Color(0xFF9A9A9A)
private const val NEW = "#new"
private const val ALL = "#all"
private const val HIDDEN = "#hidden"
private const val HIDDEN_ITEM = "#h:"
private const val TABS = "#tabs"
private const val EMPTY = "#empty"

enum class Group(val label: Int) { ALBUM(R.string.tab_albums), APP(R.string.tab_apps), GAME(R.string.tab_games) }

/** What the pane shows and where, shared with the controller. [row] is the text row the controller is on, if any. */
class PaneState(tab: Group, showHidden: Boolean) {
    val grid = LazyGridState()
    /** Whether any capture has a record: without one there is only the album list, and no tabs. */
    var grouped by mutableStateOf(false)
    private var picked by mutableStateOf(tab)
    var tab: Group
        get() = if (grouped) picked else Group.ALBUM
        set(value) { picked = value }
    var showHidden by mutableStateOf(showHidden)
    var row by mutableStateOf<String?>(null)
    var origin = IntOffset.Zero

    /** The key of the entry that stands for the [selected] album. */
    fun keyOf(selected: String?, hidden: List<Album>) =
        row ?: if (selected == null) ALL else if (hidden.any { it.key == selected }) HIDDEN_ITEM + selected else selected

    fun placeOf(key: String) = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.let { grid.placeOf(origin, it) }

    suspend fun reveal(key: String, keys: List<String>) = grid.reveal(keys.indexOf(key).coerceAtLeast(0) + if (grouped && key != ALL) 1 else 0)

    companion object {
        val Saver = listSaver<PaneState, Any>({ listOf(it.picked.name, it.showHidden) }, { PaneState(Group.valueOf(it[0] as String), it[1] as Boolean) })
    }
}

@Composable
fun rememberPaneState(selected: String?, grouped: Boolean) = rememberSaveable(saver = PaneState.Saver) {
    PaneState(if (selected?.startsWith(APP_KEY) == true) Group.APP else if (selected?.startsWith(GAME_KEY) == true) Group.GAME else Group.ALBUM, false)
}.also { it.grouped = grouped }

/** The open tab's entries row by row, as the pane lays them out in [cols] columns. */
fun paneRows(
    tab: Group, cols: Int, albums: List<Album>, hidden: List<Album>, apps: List<Album>, games: List<Album>,
    trash: Boolean, menus: Boolean, showHidden: Boolean,
): List<List<String>> {
    val tiles = listOf(ALL) + when (tab) {
        Group.APP -> apps.map { it.key }
        Group.GAME -> games.map { it.key }
        Group.ALBUM -> albums.map { it.key } + listOfNotNull(TRASH_KEY.takeIf { trash })
    }
    val rows = tiles.chunked(cols)
    if (tab != Group.ALBUM) return rows
    val folded = if (hidden.isEmpty()) emptyList() else
        listOf(listOf(HIDDEN)) + if (showHidden) hidden.map { HIDDEN_ITEM + it.key }.chunked(cols) else emptyList()
    return rows + (if (menus) listOf(listOf(NEW)) else emptyList()) + folded
}

/** The album a pane entry selects: null is all photos, and the text rows select nothing. */
fun albumKeyOf(entry: String): String? = if (entry == ALL) null else entry.removePrefix(HIDDEN_ITEM)

fun isTextRow(entry: String) = entry == NEW || entry == HIDDEN

fun isNewRow(entry: String) = entry == NEW

/**
 * Album, app or game list, switched at the top when there are captures with records. [apps] and [games] are capture groups, newest first.
 * One or two columns: all photos, albums in the user's order, trash, new album, then hidden albums behind "···".
 * A horizontal swipe switches columns. On an album or app, holding still opens its menu; dragging an album on from there closes it and reorders.
 * Where [app] gives a package, the tile shows that app's icon instead of the [cover].
 * [onMenu] gets the held tile's place and [onMenuClose] says whether that menu was still up. [onMenu] null (picking for another app) leaves only selection.
 */
@Composable
fun AlbumPane(
    state: PaneState, all: List<Media>, albums: List<Album>, hidden: List<Album>, apps: List<Album>, games: List<Album>, cover: (Album) -> Media?, app: (Album) -> String?, trashCount: Int?, selected: String?,
    cols: Int, onCols: (Int) -> Unit, onSelect: (String?) -> Unit,
    onNew: (IntRect) -> Unit, onMenu: ((Album, Boolean, IntRect) -> Unit)?, onMenuClose: () -> Boolean, onReorder: (List<String>) -> Unit,
) {
    val width by animateDpAsState(150.dp * cols, tween(ZOOM_ANIM_MS), label = "albumPane")
    val grid = state.grid
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var order by remember { mutableStateOf<List<String>?>(null) }
    var dragKey by remember { mutableStateOf<String?>(null) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var grab by remember { mutableStateOf(Offset.Zero) }
    val colsNow by rememberUpdatedState(cols)
    val onColsNow by rememberUpdatedState(onCols)
    val albumsNow by rememberUpdatedState(albums)
    val hiddenNow by rememberUpdatedState(hidden)
    val appsNow by rememberUpdatedState(apps)
    val onMenuNow by rememberUpdatedState(onMenu)
    val onMenuCloseNow by rememberUpdatedState(onMenuClose)
    val onReorderNow by rememberUpdatedState(onReorder)
    val shown = order?.let { keys -> keys.mapNotNull { k -> albums.firstOrNull { it.key == k } } } ?: albums

    // the tab row arrives above the first tile, which the grid would otherwise keep in place
    LaunchedEffect(state.grouped) { if (state.grouped && grid.firstVisibleItemIndex <= 1) grid.scrollToItem(0) }

    fun keyAt(at: Offset) = grid.layoutInfo.visibleItemsInfo.firstOrNull { IntRect(it.offset, it.size).contains(at.round()) }

    LazyVerticalGrid(
        GridCells.Fixed(cols),
        Modifier.width(width).fillMaxHeight().background(PaneBg)
            .onGloballyPositioned { state.origin = it.positionInRoot().round() }
            .pointerInput(Unit) {
                var dx = 0f
                detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = {
                    val next = if (dx > 40.dp.toPx()) 2 else if (dx < -40.dp.toPx()) 1 else colsNow
                    if (next != colsNow) onColsNow(next)
                }) { _, d -> dx += d }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val slop = viewConfiguration.touchSlop
                    val still = heldStill(down)
                    val menu = onMenuNow
                    if (!still || menu == null) return@awaitEachGesture
                    val hit = keyAt(down.position) ?: return@awaitEachGesture
                    val key = hit.key as? String ?: return@awaitEachGesture
                    val album = albumsNow.firstOrNull { it.key == key }
                    val hiddenAlbum = hiddenNow.firstOrNull { HIDDEN_ITEM + it.key == key }
                    val held = album ?: hiddenAlbum ?: appsNow.firstOrNull { it.key == key } ?: return@awaitEachGesture
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (album != null) { grab = down.position - hit.offset.toOffset(); pointer = down.position }
                    menu(held, hiddenAlbum != null, grid.placeOf(state.origin, hit))
                    var moved = false
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        val c = e.changes.firstOrNull { it.id == down.id } ?: break
                        e.changes.forEach { it.consume() }
                        if (!c.pressed) break
                        if (album == null || (!moved && (c.position - down.position).getDistance() <= slop)) continue
                        if (!moved) { if (!onMenuCloseNow()) continue; moved = true; dragKey = key; order = albumsNow.map { it.key } }
                        pointer = c.position
                        val list = order!!
                        val over = keyAt(c.position)?.key as? String
                        if (over != null && over != key && over in list) order = list.toMutableList().apply { remove(key); add(list.indexOf(over), key) }
                        val edge = 48.dp.toPx()
                        val dy = if (c.position.y < edge) -24f else if (c.position.y > size.height - edge) 24f else 0f
                        if (dy != 0f) scope.launch { grid.scrollBy(dy) }
                    }
                    if (moved) order?.let { if (it != albumsNow.map { a -> a.key }) onReorderNow(it) }
                    order = null; dragKey = null
                }
            },
        grid,
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        if (state.grouped) item(TABS, span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 4.dp)) {
                Group.entries.forEach { g -> Tab(stringResource(g.label), state.tab == g, Modifier.weight(1f)) { state.tab = g; state.row = null } }
            }
        }
        val entries = paneRows(state.tab, cols, shown, hidden, apps, games, trashCount != null, onMenu != null, state.showHidden).flatten()
        val byKey = (shown + apps + games).associateBy { it.key } + hidden.associateBy { HIDDEN_ITEM + it.key }
        items(entries, key = { it }, span = { GridItemSpan(if (isTextRow(it)) maxLineSpan else 1) }) { key ->
            val focused = state.row == key
            when (key) {
                ALL -> AlbumTile(stringResource(R.string.all_photos), all.size, all.firstOrNull(), selected == null) { onSelect(null) }
                TRASH_KEY -> AlbumTile(stringResource(R.string.trash), trashCount ?: 0, null, selected == TRASH_KEY, icon = Icons.Outlined.Delete) { onSelect(TRASH_KEY) }
                NEW -> TextRow(stringResource(R.string.new_album_row), focused, onNew)
                HIDDEN -> TextRow(stringResource(R.string.hidden_albums_row, hidden.size), focused) { state.showHidden = !state.showHidden }
                else -> {
                    val a = byKey.getValue(key)
                    val album = albumKeyOf(key)
                    val lifted = key == dragKey
                    AlbumTile(
                        a.name, a.items.size, cover(a), selected == album,
                        if (key.startsWith(HIDDEN_ITEM)) Modifier.alpha(0.6f) else Modifier.zIndex(if (lifted) 1f else 0f).graphicsLayer {
                            if (!lifted) return@graphicsLayer
                            val at = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.offset?.toOffset() ?: return@graphicsLayer
                            translationX = pointer.x - grab.x - at.x; translationY = pointer.y - grab.y - at.y
                            scaleX = 1.05f; scaleY = 1.05f
                        },
                        app = app(a),
                    ) { onSelect(album) }
                }
            }
        }
        val groups = if (state.tab == Group.APP) apps else games
        if (state.tab != Group.ALBUM && groups.isEmpty()) item(EMPTY, span = { GridItemSpan(maxLineSpan) }) {
            Text(stringResource(if (state.tab == Group.APP) R.string.no_app_captures else R.string.no_game_captures), Modifier.padding(15.dp), color = Dim, fontSize = 13.sp)
        }
    }
}

@Composable
private fun Tab(text: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val size = with(LocalDensity.current) { dimensionResource(R.dimen.tab_text).toSp() }
    Text(
        text, modifier.clip(RoundedCornerShape(8.dp)).background(if (on) Color(0xFF404040) else Color.Transparent)
            .clickable(onClick = onClick).padding(vertical = 6.dp),
        color = if (on) Color.White else Dim, fontSize = size, textAlign = TextAlign.Center,
    )
}

@Composable
private fun TextRow(text: String, focused: Boolean, onClick: (IntRect) -> Unit) {
    var at by remember { mutableStateOf(IntRect.Zero) }
    Text(
        text,
        Modifier.fillMaxWidth().anchor { at = it }.clickable { onClick(at) }.padding(horizontal = 7.dp, vertical = 2.dp)
            .then(if (focused) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp)) else Modifier)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        color = Dim, fontSize = 14.sp,
    )
}

@Composable
fun AlbumTile(
    title: String, count: Int, cover: Media?, selected: Boolean, modifier: Modifier = Modifier,
    icon: ImageVector? = null, app: String? = null, px: Int = 256, onClick: () -> Unit,
) {
    Column(modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 15.dp, vertical = 6.dp)) {
        val shape = RoundedCornerShape(12.dp)
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).background(CellBg)
                .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier),
        ) {
            val photo = @Composable { if (cover != null) Thumb(cover, px, Modifier.fillMaxSize(), badge = false) }
            if (app != null) AppIcon(app, Modifier.align(Alignment.Center).fillMaxSize(0.65f), photo)
            else if (cover != null) photo()
            else if (icon != null) Icon(icon, null, Modifier.align(Alignment.Center).size(48.dp), tint = Dim)
            Text(
                "$count", Modifier.padding(6.dp).background(Color.White, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp),
                color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            )
        }
        Text(title, Modifier.padding(top = 6.dp), color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
