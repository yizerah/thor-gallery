package app.thor.gallery

import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import kotlin.math.abs

private const val STICK_DEAD_ZONE = 0.25f

val DPAD = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)

/** One layer's controller handling: [key] gets presses and repeats and says whether it used them, [stick] the left stick's sideways tilt. */
private class Pad(val key: (KeyEvent) -> Boolean, val stick: ((Float) -> Unit)?)

/**
 * Hands controller input to the topmost layer; what it leaves goes on to the system's own focus and back handling. Other
 * apps' overlays stay hidden while it shows, so none can pass off its own picture as this app's buttons.
 */
abstract class PadActivity : ComponentActivity() {
    private val pads = mutableListOf<Pad>()
    private val down = HashSet<Int>()
    private val used = HashSet<Int>()
    private var tilted = false

    /** Whether the controller was used more recently than the touch screen. */
    var padInUse = false
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setHideOverlayWindows(true)
    }

    fun isDown(code: Int) = code in down

    fun addPad(key: (KeyEvent) -> Boolean, stick: ((Float) -> Unit)?): () -> Unit {
        val pad = Pad(key, stick)
        top?.stick?.invoke(0f)
        pads += pad
        return { pads -= pad }
    }

    private val top get() = pads.lastOrNull()

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (KeyEvent.isGamepadButton(e.keyCode) || e.keyCode in DPAD) padInUse = true
        if (e.action == KeyEvent.ACTION_DOWN) {
            down += e.keyCode
            if (top?.key?.invoke(e) == true) { used += e.keyCode; return true }
        } else if (e.action == KeyEvent.ACTION_UP) {
            down -= e.keyCode
            if (used.remove(e.keyCode)) return true
        }
        return super.dispatchKeyEvent(e)
    }

    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
        val stick = top?.stick
        if (stick != null && e.isFromSource(InputDevice.SOURCE_JOYSTICK) && e.action == MotionEvent.ACTION_MOVE) {
            val x = e.getAxisValue(MotionEvent.AXIS_X)
            val now = abs(x) > STICK_DEAD_ZONE || abs(e.getAxisValue(MotionEvent.AXIS_Y)) > STICK_DEAD_ZONE
            stick(if (abs(x) > STICK_DEAD_ZONE) x else 0f)
            val ours = now || tilted
            tilted = now
            if (ours) return true
        }
        return super.dispatchGenericMotionEvent(e)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !window.decorView.hasFocus()) findViewById<View>(android.R.id.content).requestFocus()
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        padInUse = false
        return super.dispatchTouchEvent(e)
    }
}

/** Takes the controller while composed, above the layers composed before. */
@Composable
fun OnPad(stick: ((Float) -> Unit)? = null, key: (KeyEvent) -> Boolean) {
    val activity = LocalContext.current as PadActivity
    val keyNow by rememberUpdatedState(key)
    val stickNow by rememberUpdatedState(stick)
    DisposableEffect(activity) {
        val remove = activity.addPad({ keyNow(it) }, if (stick == null) null else { x -> stickNow?.invoke(x) })
        onDispose(remove)
    }
}

/**
 * Keeps the controller inside this node: the d-pad moves the system focus, A presses, B goes back and the other buttons
 * do nothing unless [key] uses them. A new [page] puts the focus back on its first item.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun padLayer(page: Any = Unit, key: (KeyEvent) -> Boolean = { false }): Modifier {
    val activity = LocalContext.current as PadActivity
    val input = LocalInputModeManager.current
    val first = remember { FocusRequester() }
    var inside by remember { mutableStateOf(false) }
    fun enter() {
        input.requestInputMode(InputMode.Keyboard)
        first.requestFocus()
    }
    OnPad { e ->
        when {
            key(e) -> true
            !inside && (e.keyCode in DPAD || e.keyCode == KeyEvent.KEYCODE_BUTTON_A) -> { enter(); true }
            else -> KeyEvent.isGamepadButton(e.keyCode) && e.keyCode != KeyEvent.KEYCODE_BUTTON_A && e.keyCode != KeyEvent.KEYCODE_BUTTON_B
        }
    }
    LaunchedEffect(page) {
        withFrameNanos {}
        if (activity.padInUse) enter()
    }
    return Modifier.onFocusChanged { inside = it.hasFocus }.focusRequester(first).focusProperties { exit = { FocusRequester.Cancel } }.focusGroup()
}

/** Where [item] sits on screen, for a grid whose top left is at [origin]. */
fun LazyGridState.placeOf(origin: IntOffset, item: LazyGridItemInfo) =
    IntRect(origin + item.offset - IntOffset(0, layoutInfo.viewportStartOffset), item.size)

/** Scrolls only as far as needed to show the whole item at [index]. */
suspend fun LazyGridState.reveal(index: Int) {
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index }
    if (item == null) {
        val last = info.visibleItemsInfo.lastOrNull() ?: return
        scrollToItem(index, if (index > last.index) last.size.height - info.viewportSize.height else 0)
    } else {
        val above = item.offset.y - info.viewportStartOffset
        val below = item.offset.y + item.size.height - info.viewportEndOffset
        if (above < 0) scrollBy(above.toFloat()) else if (below > 0) scrollBy(below.toFloat())
    }
}
