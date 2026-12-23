package app.thor.gallery

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.util.VelocityTracker
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where the two screens sit in a two-screen capture: the top screen over the bottom one, both centred. */
class DualLayout private constructor(val width: Int, val height: Int, val top: Rect, val bottom: Rect) {
    companion object {
        private const val TOP_WIDTH = 1920
        private const val BOTTOM_WIDTH = 1240
        private const val SCREEN_HEIGHT = 1080
        private const val SLACK = 2
        /** Sizes whose screens are not where [stacked] puts them: a screenshot with 10 px between, a recording with sides cut to 8 px. */
        private val FIXED = listOf(
            DualLayout(1920, 2170, Rect(0, 0, 1920, 1080), Rect(340, 1090, 1580, 2170)),
            DualLayout(848, 960, Rect(0, 0, 848, 480), Rect(152, 480, 696, 960)),
        )
        private val STACKED = setOf(1920 to 2160, 1280 to 1440, 854 to 960, 853 to 960, 852 to 960)

        /** [m]'s layout from the screens its record places, else from its size if that is a two-screen capture, else null. */
        fun of(ctx: Context, m: Media): DualLayout? {
            val (w, h) = if (m.isVideo || (m.width > 0 && m.height > 0)) m.width to m.height else imageBounds(ctx, m)
            m.capture?.rects?.let { (top, bottom) ->
                val picture = Rect(0, 0, w, h)
                return if (picture.contains(top) && picture.contains(bottom) && top.bottom <= bottom.top) DualLayout(w, h, top, bottom) else null
            }
            return FIXED.find { it.width == w && it.height == h } ?: if (w to h in STACKED) stacked(w, h) else null
        }

        /** Both screens scaled by one factor to fit [w]×[h], stacked from the bottom up, each centred. */
        private fun stacked(w: Int, h: Int): DualLayout {
            val full = 2 * SCREEN_HEIGHT
            val scale = min(w.toFloat() / TOP_WIDTH, h.toFloat() / full)
            var y = (h - (full * scale).roundToInt().coerceAtMost(h)) / 2
            fun place(screenWidth: Int): Rect {
                val sw = (screenWidth * scale).roundToInt().coerceAtMost(w)
                val sh = (SCREEN_HEIGHT * scale).roundToInt().coerceAtMost(h - y)
                return Rect((w - sw) / 2, h - y - sh, (w - sw) / 2 + sw, h - y).also { y += sh }
            }
            val bottom = place(BOTTOM_WIDTH)
            return DualLayout(w, h, place(TOP_WIDTH), bottom)
        }
    }

    /** "top" or "bottom" when the rows [from] to [to] of the capture show that screen alone. */
    fun screenOf(from: Float, to: Float) = when {
        to <= top.bottom + SLACK -> "top"
        from >= bottom.top - SLACK -> "bottom"
        else -> null
    }

    /** The first frame of a two-screen video, cut into its top and bottom screens. */
    fun stills(ctx: Context, uri: Uri): Pair<Bitmap, Bitmap>? {
        val frame = MediaMetadataRetriever().run {
            try { setDataSource(ctx, uri); getFrameAtTime(0) } finally { release() }
        } ?: return null
        fun cut(r: Rect) = Bitmap.createBitmap(frame, r.left, r.top, r.width(), r.height())
        return cut(top) to cut(bottom)
    }
}

/** What one viewer page shows on the bottom screen: a still, and the live video over it once [renderer] has frames. */
class BottomPage(val still: Bitmap, val renderer: SplitRenderer? = null)

/**
 * A transparent window on the bottom screen that slides each page's [BottomPage] along with the viewer's pager, so the bottom app shows
 * wherever no page covers it. It never takes focus, and takes touches only while a page is in view.
 * The window stays at least [SETTLE_MS], empty if need be: removing it sooner leaves the bottom keyboard on a window that is gone.
 */
class BottomScreen(private val activity: Activity) {
    private val app = activity.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var shown: Presentation? = null
    private var stage: FrameLayout? = null
    private var shownAt = 0L
    private var position = 0f
    private val pages = HashMap<Int, BottomPage>()
    private val views = HashMap<Int, ZoomPage>()
    /** Told how far a page is dragged down, and how fast it is let go, both in heights of the screen. */
    var onDrag: (Float) -> Unit = {}
    var onLetGo: (Float) -> Unit = {}
    private val dismiss = Runnable { if (!inView()) { shown?.dismiss(); shown = null; stage = null } }

    fun put(page: Int, content: BottomPage) {
        pages[page] = content
        views.remove(page)?.let { stage?.removeView(it) }
        refresh()
    }

    fun remove(page: Int, content: BottomPage) {
        if (pages[page] !== content) return
        pages.remove(page)
        views.remove(page)?.let { stage?.removeView(it) }
        refresh()
    }

    /** Follows the pager: [to] is the current page plus how far it is dragged. */
    fun scroll(to: Float) {
        position = to
        refresh()
    }

    /** Moves the whole bottom screen down by [fraction] of its height, with the viewer being dragged closed. */
    fun drop(fraction: Float) {
        stage?.let { it.translationY = fraction * it.height }
    }

    /** Whether there is another screen to put the bottom half on. */
    val available get() = otherDisplay() != null

    /** A secure display only: an ordinary app can add displays to this list, but not secure ones. */
    private fun otherDisplay() = app.getSystemService(DisplayManager::class.java).getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        .firstOrNull { it.displayId != activity.display?.displayId && it.flags and Display.FLAG_SECURE != 0 }

    private fun inView() = pages.keys.any { abs(it - position) < 1f }

    private fun refresh() {
        if (!inView()) {
            val p = shown ?: return
            views.values.forEach { stage?.removeView(it) }
            views.clear()
            p.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            handler.removeCallbacks(dismiss)
            handler.postDelayed(dismiss, (shownAt + SETTLE_MS - SystemClock.uptimeMillis()).coerceAtLeast(0))
            return
        }
        val s = open() ?: return
        for ((page, content) in pages) {
            val v = views.getOrPut(page) { pageView(s.context, content).also { s.addView(it) } }
            if (abs(page - position) >= 1f) v.reset()
        }
        slide()
    }

    /** Puts each page where the pager has it, which takes the window's width. */
    private fun slide() {
        val s = stage ?: return
        for ((page, v) in views) v.translationX = (page - position) * s.width
    }

    private fun open(): FrameLayout? {
        handler.removeCallbacks(dismiss)
        shown?.let { it.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE); return stage }
        val p = Presentation(app, otherDisplay() ?: return null)
        val s = FrameLayout(p.context).apply { addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> slide() } }
        p.window?.run {
            addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            setFormat(PixelFormat.TRANSLUCENT)
            setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        }
        p.setContentView(s)
        p.setOnDismissListener { if (shown === p) { shown = null; stage = null; views.clear() } }
        if (runCatching { p.show() }.isFailure) return null
        shown = p
        stage = s
        shownAt = SystemClock.uptimeMillis()
        return s
    }

    private fun pageView(ctx: Context, content: BottomPage) = ZoomPage(ctx, content.still.width, content.still.height, { onDrag(it) }, { onLetGo(it) }).apply {
        setBackgroundColor(android.graphics.Color.BLACK)
        picture.addView(ImageView(ctx).apply { setImageBitmap(content.still); scaleType = ImageView.ScaleType.FIT_CENTER })
        content.renderer?.let { picture.addView(regionView(ctx, it, it.layout.bottom)) }
    }

    private companion object {
        const val SETTLE_MS = 1500L
    }
}

/**
 * Shows [picture], whose content is [w]×[h] fitted to the screen, and zooms it by pinch or double tap and moves it by dragging.
 * One finger dragged downward (clearly more down than sideways) while it is not zoomed goes to [onDrag] and [onLetGo] instead.
 */
private class ZoomPage(
    ctx: Context, private val w: Int, private val h: Int, private val onDrag: (Float) -> Unit, private val onLetGo: (Float) -> Unit,
) : FrameLayout(ctx) {
    val picture = FrameLayout(ctx).also { addView(it) }
    private var span = 0f
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val speed = VelocityTracker()
    private var from = Offset.Zero
    private var last = Offset.Zero
    /** Whether the finger is dragging the page down, null until it has moved enough to tell. */
    private var dropping: Boolean? = null
    private val touch = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            picture.animate().cancel()
            place(picture.translationX - dx, picture.translationY - dy)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val s = if (picture.scaleX > 1.01f) 1f else DOUBLE_TAP_ZOOM
            picture.animate().setDuration(ZOOM_ANIM_MS.toLong()).scaleX(s).scaleY(s)
                .translationX(clamp((e.x - width / 2f) * (1 - s), roomX(s))).translationY(clamp((e.y - height / 2f) * (1 - s), roomY(s)))
            return true
        }
    }).apply { setIsLongpressEnabled(false) }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val now = if (e.pointerCount > 1 && e.actionMasked == MotionEvent.ACTION_MOVE) hypot(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0)) else 0f
        if (span > 0f && now > 0f) zoom(now / span, (e.getX(0) + e.getX(1)) / 2, (e.getY(0) + e.getY(1)) / 2)
        span = now
        touch.onTouchEvent(e)
        dragDown(e)
        return true
    }

    /** Works in the display's coordinates, as this view moves along with the finger. */
    private fun dragDown(e: MotionEvent) {
        val at = Offset(e.rawX, e.rawY)
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            from = at
            dropping = null
            speed.resetTracking()
        }
        if (e.actionMasked != MotionEvent.ACTION_UP) speed.addPosition(e.eventTime, at)
        if (e.actionMasked == MotionEvent.ACTION_MOVE && e.pointerCount == 1) {
            val moved = at - from
            if (dropping == null && moved.getDistance() >= slop) dropping = picture.scaleX <= 1.01f && moved.y >= abs(moved.x) * 2
            if (dropping == true) onDrag((at.y - last.y) / height)
        } else if (e.actionMasked != MotionEvent.ACTION_DOWN) {
            if (dropping == true) onLetGo(if (e.actionMasked == MotionEvent.ACTION_UP) speed.calculateVelocity().y / height else 0f)
            dropping = false
        }
        last = at
    }

    /** Scales the picture by [by] around the screen point [atX], [atY]. */
    private fun zoom(by: Float, atX: Float, atY: Float) {
        picture.animate().cancel()
        val s = (picture.scaleX * by).coerceIn(1f, MAX_ZOOM)
        val k = s / picture.scaleX
        val x = atX - width / 2f
        val y = atY - height / 2f
        picture.scaleX = s
        picture.scaleY = s
        place(x - (x - picture.translationX) * k, y - (y - picture.translationY) * k)
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) = reset()

    fun reset() {
        picture.animate().cancel()
        picture.scaleX = 1f
        picture.scaleY = 1f
        place(0f, 0f)
    }

    private fun fit() = min(width.toFloat() / w, height.toFloat() / h)
    private fun roomX(s: Float) = max(0f, (w * fit() * s - width) / 2)
    private fun roomY(s: Float) = max(0f, (h * fit() * s - height) / 2)
    private fun clamp(v: Float, room: Float) = v.coerceIn(-room, room)

    /** Moves the picture, keeping it over the screen on any axis where it is larger than the screen. */
    private fun place(x: Float, y: Float) {
        picture.translationX = clamp(x, roomX(picture.scaleX))
        picture.translationY = clamp(y, roomY(picture.scaleY))
    }
}

/** Takes video frames on [input] and draws chosen regions of each frame onto separate window surfaces. */
class SplitRenderer(val layout: DualLayout) {
    private val thread = HandlerThread("split").apply { start() }
    private val handler = Handler(thread.looper)
    private lateinit var display: EGLDisplay
    private lateinit var config: EGLConfig
    private lateinit var context: EGLContext
    private lateinit var idle: EGLSurface
    private lateinit var texture: SurfaceTexture
    private val outputs = LinkedHashMap<Rect, EGLSurface>()
    private val matrix = FloatArray(16)
    private var program = 0
    private var framed = false
    lateinit var input: Surface
        private set

    init {
        onThread { setUp() }
    }

    fun attach(region: Rect, surface: Surface) = onThread {
        outputs[region] = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (framed) draw()
    }

    fun detach(region: Rect) = onThread {
        outputs.remove(region)?.let { EGL14.eglDestroySurface(display, it) }
        EGL14.eglMakeCurrent(display, idle, idle, context)
    }

    fun release() {
        onThread {
            outputs.values.forEach { EGL14.eglDestroySurface(display, it) }
            outputs.clear()
            texture.release()
            input.release()
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, idle)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
        thread.quitSafely()
    }

    private fun onThread(block: () -> Unit) {
        val done = CountDownLatch(1)
        if (handler.post { try { block() } finally { done.countDown() } }) done.await()
    }

    private fun setUp() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)
        val configs = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(
            display,
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
            ),
            0, configs, 0, 1, IntArray(1), 0,
        )
        config = configs[0]!!
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        idle = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, idle, idle, context)
        program = link(VERTEX, FRAGMENT)
        val tex = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        texture = SurfaceTexture(tex)
        texture.setOnFrameAvailableListener({
            EGL14.eglMakeCurrent(display, idle, idle, context)
            texture.updateTexImage()
            texture.getTransformMatrix(matrix)
            framed = true
            draw()
        }, handler)
        input = Surface(texture)
    }

    private fun draw() {
        for ((r, out) in outputs) {
            EGL14.eglMakeCurrent(display, out, out, context)
            val size = IntArray(2)
            EGL14.eglQuerySurface(display, out, EGL14.EGL_WIDTH, size, 0)
            EGL14.eglQuerySurface(display, out, EGL14.EGL_HEIGHT, size, 1)
            val k = min(size[0].toFloat() / r.width(), size[1].toFloat() / r.height())
            val w = (r.width() * k).toInt()
            val h = (r.height() * k).toInt()
            GLES20.glViewport(0, 0, size[0], size[1])
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glViewport((size[0] - w) / 2, (size[1] - h) / 2, w, h)
            GLES20.glUseProgram(program)
            val u0 = (r.left + 0.5f) / layout.width
            val u1 = (r.right - 0.5f) / layout.width
            val v0 = 1 - (r.bottom - 0.5f) / layout.height
            val v1 = 1 - (r.top + 0.5f) / layout.height
            val quad = floats(-1f, -1f, u0, v0, 1f, -1f, u1, v0, -1f, 1f, u0, v1, 1f, 1f, u1, v1)
            val pos = GLES20.glGetAttribLocation(program, "aPos")
            val uv = GLES20.glGetAttribLocation(program, "aTex")
            quad.position(0)
            GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, quad)
            GLES20.glEnableVertexAttribArray(pos)
            quad.position(2)
            GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, quad)
            GLES20.glEnableVertexAttribArray(uv)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uSt"), 1, false, matrix, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGL14.eglSwapBuffers(display, out)
        }
    }

    private fun floats(vararg v: Float) =
        ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(v) }

    private fun link(vs: String, fs: String): Int {
        fun shader(type: Int, src: String) = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, src); GLES20.glCompileShader(it) }
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, shader(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(it, shader(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(it)
        }
    }

    private companion object {
        const val VERTEX = """
            attribute vec2 aPos;
            attribute vec2 aTex;
            uniform mat4 uSt;
            varying vec2 vTex;
            void main() { gl_Position = vec4(aPos, 0.0, 1.0); vTex = (uSt * vec4(aTex, 0.0, 1.0)).xy; }
        """
        const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTex;
            varying vec2 vTex;
            void main() { gl_FragColor = texture2D(uTex, vTex); }
        """
    }
}

/** A view that shows [region] of [renderer]'s video while it is on screen; it stays see-through until the first frame. */
fun regionView(ctx: Context, renderer: SplitRenderer, region: Rect) = TextureView(ctx).apply {
    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
        private var surface: Surface? = null
        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
            surface = Surface(st).also { renderer.attach(region, it) }
        }
        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}
        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
            renderer.detach(region)
            surface?.release()
            return true
        }
        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
    }
}
