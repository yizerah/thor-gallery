package app.thor.gallery

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val MIN_ROWS = 2
const val MAX_ROWS = 6
const val ZOOM_ANIM_MS = 220

private val Bg = Color(0xFF101010)
private val CellBg = Color(0xFF1E1E1E)
private val Dim = Color(0xFF9A9A9A)
private val GridGap = 2.dp

@Composable
fun GalleryTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF8AB4F8)), content = content)

/** Where a popover opens, and the held item it redraws enlarged there. */
private class Spot(val at: IntRect, val item: (@Composable () -> Unit)? = null)

private sealed interface Pop {
    val spot: Spot
    data class AlbumMenu(val album: Album, val hidden: Boolean, override val spot: Spot) : Pop
    data class PhotoMenu(val media: Media, override val spot: Spot) : Pop
    data class Rename(val album: Album, override val spot: Spot) : Pop
    data class Props(val album: Album, override val spot: Spot) : Pop
    data class Target(val move: Boolean, val items: List<Media>, override val spot: Spot) : Pop
    data class NewAlbum(val then: Target?, override val spot: Spot) : Pop
    data class Cover(val album: Album, override val spot: Spot) : Pop
    data class Delete(val album: Album, override val spot: Spot) : Pop
    data class Discard(val items: List<Media>, val forever: Boolean, override val spot: Spot) : Pop
    data class Picked(val items: List<Media>, override val spot: Spot) : Pop
}

/** A held in selection mode: the photo it started on and what was chosen before. */
private class Stroke(val from: Uri, val base: Set<Uri>)

/** [base] with every photo from [from] to [to] added, or removed when [on] is false. */
private fun ranged(items: List<Media>, base: Set<Uri>, from: Uri, to: Int, on: Boolean): Set<Uri>? {
    val start = items.indexOfFirst { it.uri == from }
    if (start < 0 || to !in items.indices) return null
    val range = items.subList(min(start, to), max(start, to) + 1).map { it.uri }
    return if (on) base + range else base - range
}

private data class Opened(val list: List<Media>, val index: Int, val info: Boolean)

/**
 * The main screen: albums on the left, the chosen album's grid on the right. [trash] null and [onPick] non-null
 * mean another app is picking a photo: no trash, menus or selection mode.
 */
@Composable
fun GalleryScreen(
    items: List<Media>?, trash: List<Media>?, prefs: AlbumPrefs, rows: Int, onRows: (Int) -> Unit,
    albumCols: Int, onAlbumCols: (Int) -> Unit, onPick: ((Media) -> Unit)?,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val real = remember(items) { MediaRepo.albums(ctx, items.orEmpty()) }
    LaunchedEffect(real) {
        val made = prefs.created
        prefs.forgetCreated(withContext(Dispatchers.IO) { made.filter { FileOps.dirOf(ctx, it)?.isDirectory == false } })
    }
    val arranged = remember(real, prefs.created, prefs.order) {
        val known = real.mapTo(HashSet()) { it.key }
        val rank = prefs.order.withIndex().associate { (i, k) -> k to i }
        (real + prefs.created.filter { it !in known }.map { MediaRepo.album(ctx, it, emptyList()) }).sortedBy { rank[it.key] ?: Int.MAX_VALUE }
    }
    val albums = arranged.filter { it.key !in prefs.hidden }
    val hidden = arranged.filter { it.key in prefs.hidden }
    val allItems = remember(items, prefs.hidden, prefs.hideInAll) {
        if (prefs.hideInAll) items.orEmpty().filter { it.albumKey !in prefs.hidden } else items.orEmpty()
    }
    val apps = remember(items) { MediaRepo.apps(items.orEmpty()) { appName(ctx, it) } }
    val games = remember(items) { MediaRepo.games(items.orEmpty()) { appName(ctx, it) } }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val inTrash = selected == TRASH_KEY && trash != null
    val album = (arranged + apps + games).firstOrNull { it.key == selected }
    val shown = when { inTrash -> trash.orEmpty(); album != null -> album.items; else -> allItems }
    val grid = remember(selected) { LazyGridState() }
    var opened by remember { mutableStateOf<Opened?>(null) }
    var pop by remember { mutableStateOf<Pop?>(null) }
    var sel by remember(selected) { mutableStateOf<Set<Uri>?>(null) }
    var settings by rememberSaveable { mutableStateOf(false) }
    val chosen = shown.filter { sel?.contains(it.uri) == true }
    val request = rememberMediaRequest()
    fun ask(pi: PendingIntent, then: () -> Unit = {}) = request(pi) { sel = null; then() }
    val covers = remember(items, prefs.covers) {
        val byUri = items.orEmpty().associateBy { it.uri.toString() }
        prefs.covers.mapValues { byUri[it.value] }
    }
    fun coverOf(a: Album) = covers[a.key] ?: a.items.firstOrNull()
    fun iconOf(a: Album) = if (a.key.startsWith(APP_KEY) && covers[a.key] == null) a.key.removePrefix(APP_KEY) else null
    fun toTrash(list: List<Media>, on: Boolean, then: () -> Unit = {}) = ask(MediaStore.createTrashRequest(ctx.contentResolver, list.map { it.uri }, on), then)
    fun deleteForever(list: List<Media>) = ask(MediaStore.createDeleteRequest(ctx.contentResolver, list.map { it.uri }))
    fun transfer(list: List<Media>, key: String, move: Boolean) = scope.launch {
        val n = withContext(Dispatchers.IO) { FileOps.transfer(ctx, list, key, move) }
        toast(ctx, ctx.resources.getQuantityString(if (move) R.plurals.items_moved else R.plurals.items_copied, n, n))
        sel = null
    }
    fun deleteAlbum(a: Album) {
        val forget = {
            prefs.forget(a.key)
            if (selected == a.key) selected = null
            scope.launch(Dispatchers.IO) { FileOps.removeIfEmpty(ctx, a.key) }
        }
        if (a.items.isEmpty()) { forget(); return }
        toTrash(a.items, true) { forget() }
    }
    BackHandler(sel != null) { sel = null }
    val dismiss = { pop = null }
    val pane = rememberPaneState(selected, grouped = apps.isNotEmpty())
    var cursor by remember(selected) { mutableStateOf<Int?>(null) }
    var gridAt by remember { mutableStateOf(IntOffset.Zero) }
    var stroke by remember { mutableStateOf<Stroke?>(null) }
    fun photoSpot(m: Media, at: IntRect) = Spot(at) {
        Box(Modifier.shadow(12.dp).background(CellBg)) { Cell(m, at.width * 3 / 2, if (inTrash) daysLeft(ctx) else null) }
    }
    fun albumSpot(a: Album, at: IntRect) = Spot(at) {
        AlbumTile(
            a.name, a.items.size, coverOf(a), selected == a.key,
            Modifier.shadow(12.dp, RoundedCornerShape(12.dp)).background(PaneBg, RoundedCornerShape(12.dp)), app = iconOf(a), px = 512, onClick = dismiss,
        )
    }
    fun photoMenu(i: Int, at: IntRect) { pop = Pop.PhotoMenu(shown[i], photoSpot(shown[i], at)) }
    fun albumMenu(a: Album, isHidden: Boolean, at: IntRect) { pop = Pop.AlbumMenu(a, isHidden, albumSpot(a, at)) }
    fun paneEntries() = paneRows(pane.tab, albumCols, albums, hidden, apps, games, trash != null, onPick == null, pane.showHidden)
    fun focusCell(i: Int) {
        cursor = i
        scope.launch { grid.reveal(i) }
    }
    fun enterGrid() {
        if (shown.isEmpty()) return
        pane.row = null
        focusCell(grid.layoutInfo.visibleItemsInfo.firstOrNull { it.offset.y >= 0 }?.index ?: grid.firstVisibleItemIndex)
    }
    fun movePane(code: Int) {
        val rows = paneEntries()
        val now = pane.keyOf(selected, hidden)
        val r = rows.indexOfFirst { now in it }
        val c = if (r < 0) 0 else rows[r].indexOf(now)
        val next = if (r < 0) {
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) return enterGrid() else rows[0][0]
        } else when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> rows.getOrNull(r - 1)?.let { it[min(c, it.lastIndex)] }
            KeyEvent.KEYCODE_DPAD_DOWN -> rows.getOrNull(r + 1)?.let { it[min(c, it.lastIndex)] }
            KeyEvent.KEYCODE_DPAD_LEFT -> rows[r].getOrNull(c - 1)
            else -> rows[r].getOrNull(c + 1) ?: return enterGrid()
        } ?: return
        if (isTextRow(next)) pane.row = next
        else {
            pane.row = null
            selected = albumKeyOf(next)
        }
        scope.launch { pane.reveal(next, rows.flatten()) }
    }
    val activity = ctx as PadActivity
    fun moveGrid(i: Int, code: Int) {
        val cols = grid.layoutInfo.visibleItemsInfo.map { it.offset.x }.distinct().size.coerceAtLeast(1)
        val to = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> i - cols
            KeyEvent.KEYCODE_DPAD_DOWN -> if (i / cols < shown.lastIndex / cols) min(i + cols, shown.lastIndex) else return
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (i % cols < cols - 1) i + 1 else return
            else -> {
                if (i % cols > 0) i - 1
                else {
                    if (sel == null) cursor = null
                    return
                }
            }
        }
        if (to !in shown.indices) return
        focusCell(to)
        val s = stroke?.takeIf { activity.isDown(KeyEvent.KEYCODE_BUTTON_A) } ?: return
        ranged(shown, s.base, s.from, to, s.from !in s.base)?.let { sel = it }
    }
    OnPad { e ->
        val code = e.keyCode
        if (code !in DPAD && !KeyEvent.isGamepadButton(code)) return@OnPad false
        if (code !in DPAD && e.repeatCount > 0) return@OnPad true
        val at = cursor?.coerceAtMost(shown.lastIndex)?.takeIf { it >= 0 }
        fun cell() = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }?.let { grid.placeOf(gridAt, it) }
        fun firstCell() = grid.layoutInfo.visibleItemsInfo.firstOrNull()?.let { grid.placeOf(gridAt, it) }
        val entry = pane.keyOf(selected, hidden)
        fun focused(among: List<Album>) = among.firstOrNull { pane.row == null && it.key == albumKeyOf(entry) }
        when (code) {
            in DPAD -> if (at != null) moveGrid(at, code) else if (sel != null) enterGrid() else movePane(code)
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1 -> if (sel == null && pane.grouped) {
                val step = if (code == KeyEvent.KEYCODE_BUTTON_L1) -1 else 1
                Group.entries.getOrNull(pane.tab.ordinal + step)?.let { tab ->
                    pane.tab = tab
                    pane.row = null
                    cursor = null
                    val keys = paneEntries().flatten()
                    if (pane.keyOf(selected, hidden) !in keys) selected = null
                    scope.launch { pane.reveal(pane.keyOf(selected, hidden), keys) }
                }
            }
            KeyEvent.KEYCODE_BUTTON_A -> {
                val row = pane.row
                val chosenNow = sel
                stroke = null
                when {
                    at != null && chosenNow != null -> {
                        val s = Stroke(shown[at].uri, chosenNow)
                        stroke = s
                        sel = ranged(shown, s.base, s.from, at, s.from !in s.base)
                    }
                    at != null -> if (onPick != null) onPick(shown[at]) else opened = Opened(shown, at, false)
                    row == null -> enterGrid()
                    isNewRow(row) -> pane.placeOf(row)?.let { pop = Pop.NewAlbum(null, Spot(it)) }
                    else -> pane.showHidden = !pane.showHidden
                }
            }
            KeyEvent.KEYCODE_BUTTON_B -> if (at != null && sel == null) cursor = null else return@OnPad false
            KeyEvent.KEYCODE_BUTTON_SELECT -> if (onPick == null) {
                if (sel != null) sel = null
                else if (shown.isNotEmpty()) {
                    if (at == null) enterGrid()
                    sel = emptySet()
                }
            }
            KeyEvent.KEYCODE_BUTTON_START -> if (onPick == null && sel == null) settings = true
            KeyEvent.KEYCODE_BUTTON_Y -> if (onPick == null) {
                if (sel != null) { if (chosen.isNotEmpty()) (cell() ?: firstCell())?.let { pop = Pop.Picked(chosen, Spot(it)) } }
                else if (at != null) cell()?.let { photoMenu(at, it) }
                else focused(albums + hidden + apps)?.let { a -> pane.placeOf(entry)?.let { albumMenu(a, a in hidden, it) } }
            }
            KeyEvent.KEYCODE_BUTTON_X -> if (onPick == null) {
                if (sel != null) { if (chosen.isNotEmpty()) (cell() ?: firstCell())?.let { pop = Pop.Discard(chosen, inTrash, Spot(it)) } }
                else if (at != null) cell()?.let { pop = Pop.Discard(listOf(shown[at]), inTrash, Spot(it)) }
                else focused(albums + hidden)?.let { a -> pane.placeOf(entry)?.let { pop = Pop.Delete(a, albumSpot(a, it)) } }
            }
        }
        true
    }

    Box(Modifier.fillMaxSize().background(Bg)) {
        Row(Modifier.fillMaxSize()) {
            AlbumPane(
                pane, allItems, albums, hidden, apps, games, ::coverOf, ::iconOf, trash?.size, selected, albumCols, onAlbumCols, onSelect = { pane.row = null; selected = it },
                onNew = { pop = Pop.NewAlbum(null, Spot(it)) },
                onMenu = if (onPick == null) ::albumMenu else null, onMenuClose = { (pop is Pop.AlbumMenu).also { if (it) dismiss() } },
                onReorder = { keys ->
                    val next = ArrayDeque(keys)
                    prefs.reorder(arranged.map { if (it.key in keys) next.removeFirst() else it.key } + next)
                },
            )
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Header(if (inTrash) stringResource(R.string.trash) else album?.name ?: stringResource(R.string.all_photos), shown.size) {
                    when {
                        onPick != null -> Text(stringResource(R.string.pick_hint), color = Dim, fontSize = 13.sp)
                        sel != null -> {
                            Text(stringResource(R.string.selected_count, chosen.size), color = Color.White, fontSize = 14.sp)
                            val some = chosen.isNotEmpty()
                            if (inTrash) {
                                Action(Icons.Outlined.RestoreFromTrash, stringResource(R.string.restore), some) { toTrash(chosen, false) }
                                Action(Icons.Outlined.DeleteForever, stringResource(R.string.delete_forever), some) { pop = Pop.Discard(chosen, true, Spot(it)) }
                            } else {
                                Action(Icons.Outlined.Share, stringResource(R.string.share), some) { share(ctx, chosen) }
                                Action(Icons.Outlined.ContentCopy, stringResource(R.string.copy), some) { pop = Pop.Target(false, chosen, Spot(it)) }
                                Action(Icons.Outlined.DriveFileMove, stringResource(R.string.move), some) { pop = Pop.Target(true, chosen, Spot(it)) }
                                Action(Icons.Outlined.Delete, stringResource(R.string.delete), some) { pop = Pop.Discard(chosen, false, Spot(it)) }
                            }
                            Action(Icons.Outlined.Close, stringResource(R.string.end_selection)) { sel = null }
                        }
                        else -> {
                            Action(Icons.Outlined.Checklist, stringResource(R.string.select), shown.isNotEmpty()) { sel = emptySet() }
                            Action(Icons.Outlined.Settings, stringResource(R.string.settings)) { settings = true }
                        }
                    }
                }
                when {
                    items == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                    shown.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) { Text(stringResource(if (inTrash) R.string.trash_empty else R.string.no_media), color = Dim) }
                    else -> MediaGrid(
                        shown, rows, onRows, grid, sel, if (inTrash) daysLeft(ctx) else null, cursor?.coerceAtMost(shown.lastIndex), { gridAt = it },
                        onLongPress = if (onPick == null && sel == null) ::photoMenu else null,
                        onSelection = { sel = it },
                    ) { i ->
                        val m = shown[i]
                        when {
                            onPick != null -> onPick(m)
                            sel != null -> sel = sel!!.let { if (m.uri in it) it - m.uri else it + m.uri }
                            else -> opened = Opened(shown, i, false)
                        }
                    }
                }
            }
        }
        if (settings) SettingsScreen(prefs) { settings = false }
        opened?.let { o ->
            Viewer(o.list, o.index, prefs, o.info) { seen ->
                opened = null
                val i = shown.indexOfFirst { it.uri == seen }
                if (i >= 0) {
                    if (cursor != null) cursor = i
                    scope.launch { grid.reveal(i) }
                }
            }
        }

        pop?.let { p ->
            Popover(p.spot.at, dismiss, p.spot.item, page = p) {
                when (p) {
                    is Pop.PhotoMenu -> {
                        val m = p.media
                        val one = listOf(m)
                        val details = MenuItem(stringResource(R.string.details), Icons.Outlined.Info) {
                            val i = shown.indexOfFirst { it.uri == m.uri }
                            opened = if (i < 0) Opened(one, 0, true) else Opened(shown, i, true)
                        }
                        val groups = if (inTrash) listOf(
                            listOf(MenuItem(stringResource(R.string.restore), Icons.Outlined.RestoreFromTrash) { toTrash(one, false) }, details),
                            listOf(MenuItem(stringResource(R.string.delete_forever), Icons.Outlined.DeleteForever, danger = true) { pop = Pop.Discard(one, true, p.spot) }),
                        ) else listOf(
                            listOf(
                                MenuItem(stringResource(R.string.share), Icons.Outlined.Share) { share(ctx, one) },
                                MenuItem(stringResource(R.string.copy), Icons.Outlined.ContentCopy) { pop = Pop.Target(false, one, p.spot) },
                                MenuItem(stringResource(R.string.move), Icons.Outlined.DriveFileMove) { pop = Pop.Target(true, one, p.spot) },
                            ),
                            listOf(details),
                            listOf(MenuItem(stringResource(R.string.delete), Icons.Outlined.Delete, danger = true) { pop = Pop.Discard(one, false, p.spot) }),
                        )
                        MenuPanel(groups, dismiss)
                    }
                    is Pop.Picked -> MenuPanel(
                        listOf(
                            if (inTrash) listOf(MenuItem(stringResource(R.string.restore), Icons.Outlined.RestoreFromTrash) { toTrash(p.items, false) })
                            else listOf(
                                MenuItem(stringResource(R.string.copy), Icons.Outlined.ContentCopy) { pop = Pop.Target(false, p.items, p.spot) },
                                MenuItem(stringResource(R.string.move), Icons.Outlined.DriveFileMove) { pop = Pop.Target(true, p.items, p.spot) },
                            ),
                        ),
                        dismiss,
                    )
                    is Pop.AlbumMenu -> {
                        val cover = MenuItem(stringResource(R.string.cover), Icons.Outlined.Image) { pop = Pop.Cover(p.album, p.spot) }
                        val groups = if (p.album.key.startsWith(APP_KEY)) listOf(listOf(cover)) else listOf(
                            listOf(
                                MenuItem(stringResource(R.string.rename), Icons.Outlined.Edit) { pop = Pop.Rename(p.album, p.spot) },
                                MenuItem(stringResource(if (p.hidden) R.string.unhide else R.string.hide), if (p.hidden) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff) {
                                    prefs.setHidden(p.album.key, !p.hidden)
                                },
                                cover,
                            ),
                            listOf(MenuItem(stringResource(R.string.properties), Icons.Outlined.Info) { pop = Pop.Props(p.album, p.spot) }),
                            listOf(MenuItem(stringResource(R.string.delete), Icons.Outlined.Delete, danger = true) { pop = Pop.Delete(p.album, p.spot) }),
                        )
                        MenuPanel(groups, dismiss)
                    }
                    is Pop.Rename -> NamePanel(stringResource(R.string.rename), p.album.name, stringResource(R.string.capture_warning).takeIf { isCaptureFolder(p.album.key) }) { name ->
                        dismiss()
                        scope.launch {
                            val key = withContext(Dispatchers.IO) { FileOps.rename(ctx, p.album.key, name) }
                            if (key == null) toast(ctx, ctx.getString(R.string.rename_failed))
                            else { prefs.renamed(p.album.key, key); if (selected == p.album.key) selected = key }
                        }
                    }
                    is Pop.Props -> AlbumPropsPanel(p.album)
                    is Pop.Target -> AlbumPickPanel(
                        stringResource(if (p.move) R.string.move_to_album else R.string.copy_to_album), arranged, { a -> dismiss(); transfer(p.items, a.key, p.move) },
                        { pop = Pop.NewAlbum(p, p.spot) },
                    )
                    is Pop.NewAlbum -> NamePanel(stringResource(R.string.new_album), "", null) { name ->
                        dismiss()
                        scope.launch {
                            val key = withContext(Dispatchers.IO) { FileOps.create(ctx, prefs.newAlbumParent, name) }
                            when {
                                key == null -> toast(ctx, ctx.getString(R.string.create_failed))
                                p.then != null -> { prefs.addCreated(key); transfer(p.then.items, key, p.then.move) }
                                else -> { prefs.addCreated(key); selected = key }
                            }
                        }
                    }
                    is Pop.Cover -> CoverPanel(p.album, allItems, albums, coverOf(p.album).takeIf { iconOf(p.album) == null }) { m -> dismiss(); prefs.setCover(p.album.key, m?.uri) }
                    is Pop.Discard -> DeletePanel(p.items, p.forever) { dismiss(); if (p.forever) deleteForever(p.items) else toTrash(p.items, true) }
                    is Pop.Delete -> ConfirmPanel(
                        if (p.album.items.isEmpty()) stringResource(R.string.delete_empty_album_text)
                        else pluralStringResource(R.plurals.delete_album_text, p.album.items.size, p.album.items.size),
                        stringResource(R.string.delete_album),
                    ) { dismiss(); deleteAlbum(p.album) }
                }
            }
        }
    }
}

/** Launches a MediaStore trash or delete request and runs the given block once it is approved. */
@Composable
fun rememberMediaRequest(): (PendingIntent, () -> Unit) -> Unit {
    var afterOk by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == Activity.RESULT_OK) afterOk?.invoke()
        afterOk = null
    }
    return { pi, then -> afterOk = then; launcher.launch(IntentSenderRequest.Builder(pi).build()) }
}

private fun toast(ctx: Context, text: String) = Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()

private fun daysLeft(ctx: Context): (Media) -> String = { m ->
    val days = ceil((m.expiresSec * 1000 - System.currentTimeMillis()) / 86_400_000.0).toInt()
    if (days <= 0) ctx.getString(R.string.deleting_soon) else ctx.resources.getQuantityString(R.plurals.days_left, days, days)
}

@Composable
private fun Header(title: String, count: Int, actions: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().height(52.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f, fill = false), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("  $count", color = Dim, fontSize = 14.sp)
        }
        actions()
    }
}

@Composable
private fun Action(icon: ImageVector, label: String, enabled: Boolean = true, onClick: (IntRect) -> Unit) {
    var at by remember { mutableStateOf(IntRect.Zero) }
    IconButton({ onClick(at) }, Modifier.anchor { at = it }, enabled) { Icon(icon, label, tint = if (enabled) Color.White else Dim) }
}

private class PinchAnchor(val index: Int, val at: Offset)

private fun cellPx(height: Float, gap: Float, rows: Int) = (height - gap * (rows - 1)) / rows

/**
 * Square cells sized so that about [rows] rows fill the visible height; a pinch steps [rows] up or down.
 * The photo under the pinch stays near it, and the grid scales from the old cell size to the new one.
 * While [selection] is shown, holding a photo then dragging gives every photo from it to the finger the held photo's new state.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaGrid(
    items: List<Media>, rows: Int, onRows: (Int) -> Unit, state: LazyGridState, selection: Set<Uri>?, label: ((Media) -> String)?,
    cursor: Int?, onPlaced: (IntOffset) -> Unit, onLongPress: ((Int, IntRect) -> Unit)?, onSelection: (Set<Uri>) -> Unit, onOpen: (Int) -> Unit,
) {
    val rowsNow by rememberUpdatedState(rows)
    val onRowsNow by rememberUpdatedState(onRows)
    val stateNow by rememberUpdatedState(state)
    val itemsNow by rememberUpdatedState(items)
    val selectionNow by rememberUpdatedState(selection)
    val onSelectionNow by rememberUpdatedState(onSelection)
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var anchor by remember { mutableStateOf<PinchAnchor?>(null) }
    var scale by remember { mutableFloatStateOf(1f) }
    var origin by remember { mutableStateOf(TransformOrigin.Center) }
    var position by remember { mutableStateOf(IntOffset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { position = it.positionInRoot().round(); onPlaced(position) }.clipToBounds().pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var zoom = 1f
            do {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.changes.count { it.pressed } >= 2) {
                    zoom *= e.calculateZoom()
                    val step = if (zoom > 1.25f) -1 else if (zoom < 0.8f) 1 else 0
                    val next = (rowsNow + step).coerceIn(MIN_ROWS, MAX_ROWS)
                    if (step != 0) zoom = 1f
                    if (next != rowsNow) {
                        val at = e.calculateCentroid()
                        val under = stateNow.layoutInfo.visibleItemsInfo.firstOrNull { IntRect(it.offset, it.size).contains(at.round()) }
                        anchor = PinchAnchor(under?.index ?: stateNow.firstVisibleItemIndex, at)
                        val h = size.height.toFloat()
                        scale = cellPx(h, GridGap.toPx(), rowsNow) / cellPx(h, GridGap.toPx(), next)
                        origin = TransformOrigin(at.x / size.width, at.y / size.height)
                        onRowsNow(next)
                    }
                    e.changes.forEach { it.consume() }
                }
            } while (e.changes.any { it.pressed })
        }
    }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val base = selectionNow ?: return@awaitEachGesture
            if (!heldStill(down)) return@awaitEachGesture
            fun indexAt(at: Offset) = stateNow.layoutInfo.visibleItemsInfo.firstOrNull { IntRect(it.offset, it.size).contains(at.round()) }?.index
            val start = indexAt(down.position) ?: return@awaitEachGesture
            val anchored = itemsNow.getOrNull(start)?.uri ?: return@awaitEachGesture
            val adding = anchored !in base
            var last: Uri? = null
            fun reach(i: Int) {
                val to = itemsNow.getOrNull(i)?.uri ?: return
                if (to == last) return
                ranged(itemsNow, base, anchored, i, adding)?.let { last = to; onSelectionNow(it) }
            }
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            reach(start)
            var at = down.position
            val edge = 48.dp.toPx()
            val autoScroll = scope.launch {
                while (true) {
                    delay(16)
                    val dy = if (at.y < edge) -20f else if (at.y > size.height - edge) 20f else 0f
                    if (dy != 0f) { stateNow.scrollBy(dy); indexAt(at)?.let(::reach) }
                }
            }
            try {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val c = e.changes.firstOrNull { it.id == down.id } ?: break
                    e.changes.forEach { it.consume() }
                    if (!c.pressed) break
                    at = c.position
                    indexAt(at)?.let(::reach)
                }
            } finally {
                autoScroll.cancel()
            }
        }
    }) {
        val gap = with(LocalDensity.current) { GridGap.toPx() }
        val cell = cellPx(constraints.maxHeight.toFloat(), gap, rows)
        val cols = ((constraints.maxWidth + gap) / (cell + gap)).roundToInt().coerceAtLeast(1)
        val px = ((constraints.maxWidth - gap * (cols - 1)) / cols).roundToInt()
        LaunchedEffect(rows) {
            val a = anchor ?: return@LaunchedEffect
            anchor = null
            val screenRow = (a.at.y / (cell + gap)).toInt()
            state.scrollToItem((a.index / cols - screenRow).coerceAtLeast(0) * cols)
            animate(scale, 1f, animationSpec = tween(ZOOM_ANIM_MS)) { v, _ -> scale = v }
        }
        LazyVerticalGrid(
            GridCells.Fixed(cols), Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; transformOrigin = origin }, state,
            horizontalArrangement = Arrangement.spacedBy(GridGap), verticalArrangement = Arrangement.spacedBy(GridGap),
        ) {
            itemsIndexed(items, key = { _, m -> m.uri.toString() }) { i, m ->
                val on = selection?.contains(m.uri) == true
                val hold = onLongPress?.let { open ->
                    { state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == i }?.let { open(i, IntRect(position + it.offset, it.size)) }; Unit }
                }
                Box(Modifier.aspectRatio(1f).background(CellBg).combinedClickable(onLongClick = hold) { onOpen(i) }) {
                    Cell(m, px, label)
                    if (on) Box(Modifier.fillMaxSize().background(Color(0x553B82F6)))
                    if (i == cursor) Box(Modifier.fillMaxSize().border(3.dp, MaterialTheme.colorScheme.primary))
                    if (selection != null) Icon(
                        if (on) Icons.Filled.CheckCircle else Icons.Outlined.Circle, null, Modifier.align(Alignment.TopEnd).padding(6.dp),
                        tint = if (on) MaterialTheme.colorScheme.primary else Color.White,
                    )
                }
            }
        }
    }
}

/** A grid cell's picture and its [label], if any. */
@Composable
private fun BoxScope.Cell(m: Media, px: Int, label: ((Media) -> String)?) {
    Thumb(m, px, Modifier.fillMaxSize())
    label?.let {
        Text(
            it(m), Modifier.align(Alignment.BottomStart).padding(4.dp).background(Color(0xAA000000), RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp), color = Color.White, fontSize = 11.sp,
        )
    }
}

/** Waits out a long press of the finger [down]; false when it lifts, moves or is joined by another first. */
suspend fun AwaitPointerEventScope.heldStill(down: PointerInputChange): Boolean = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
    while (true) {
        val e = awaitPointerEvent(PointerEventPass.Initial)
        val c = e.changes.firstOrNull { it.id == down.id }
        if (c == null || !c.pressed || e.changes.size > 1 || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) break
    }
} == null

@Composable
fun PermissionScreen(reason: String, onOpen: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Bg), Arrangement.Center, Alignment.CenterHorizontally) {
        Text(reason, color = Color.White)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onOpen) { Text(stringResource(R.string.open_permission)) }
    }
}
