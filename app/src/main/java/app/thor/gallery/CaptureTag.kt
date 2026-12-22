package app.thor.gallery

import android.content.Context
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.util.Size
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import kotlin.math.roundToInt

data class Game(val id: String, val title: String)

/**
 * [fps] is the rate a recording was made at, 0 when the record does not say. [only] is "top" or "bottom" on a copy
 * that was cut down to that screen. [rects] are the top and bottom screen as they sit in the file's own pixels, when the record says.
 */
data class Capture(
    val top: String?, val bottom: String?, val topGame: Game?, val bottomGame: Game?,
    val fps: Int = 0, val only: String? = null, val rects: Pair<Rect, Rect>? = null,
)

object CaptureTag {
    private val PNG_IEND = byteArrayOf(0, 0, 0, 0, 'I'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(), 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
    private val PNG_KEY = "thor.capture".toByteArray()
    private val MP4_UUID = UUID.fromString("131f3fd6-2318-473e-9483-e4e935d58c1c")
    private const val MAX_TAG = 64 * 1024
    private const val PNG_TAIL = 4096
    private const val SAVE_EVERY = 1000
    private val FORMATS = setOf("png", "mp4")
    /** For [carry]: a cropped or turned copy whose remaining screens are not known. */
    const val UNPLACED = "unplaced"
    /** By file version, [none] for a file without a record. */
    private val known = ConcurrentHashMap<String, Capture>()
    private val none = Capture(null, null, null, null)
    /** Stands for a screen the record places wrongly; no picture contains it. */
    private val NOWHERE = Rect(-1, -1, -1, -1)
    private var restored = false
    @Volatile private var unsaved = false

    private fun key(m: Media) = "${m.path}:${m.size}:${m.version}"

    private fun store(ctx: Context) = File(ctx.cacheDir, "captures3.json")

    /** Loads what earlier launches read, once. */
    @Synchronized
    fun restore(ctx: Context) {
        if (restored) return
        restored = true
        runCatching {
            val o = JSONObject(store(ctx).readText())
            o.keys().forEach { k -> known[k] = if (o.isNull(k)) none else fromJson(o.getJSONObject(k)) }
        }
    }

    /** [m] with its record, if that has been read. */
    fun attach(m: Media): Media = known[key(m)]?.takeIf { it !== none }?.let { m.copy(capture = it) } ?: m

    /** Reads the record of [m] unless this version of the file has been read. */
    fun read(m: Media) {
        val path = m.path ?: return
        if (path.substringAfterLast('.').lowercase() !in FORMATS || known.containsKey(key(m))) return
        runCatching { parse(File(path)) }.onSuccess { known[key(m)] = it ?: none; unsaved = true }
    }

    /** Reads what [library] still lacks and keeps it for the next launch. */
    suspend fun readAll(ctx: Context, library: List<Media>) {
        library.forEachIndexed { i, m ->
            currentCoroutineContext().ensureActive()
            read(m)
            if ((i + 1) % SAVE_EVERY == 0) save(ctx, library)
        }
        save(ctx, library)
    }

    @Synchronized
    private fun save(ctx: Context, library: List<Media>) {
        if (!unsaved) return
        unsaved = false
        val o = JSONObject()
        library.forEach { m -> known[key(m)]?.let { o.put(key(m), if (it === none) JSONObject.NULL else toJson(it)) } }
        runCatching {
            val written = File(ctx.cacheDir, "captures.tmp")
            written.writeText(o.toString())
            check(written.renameTo(store(ctx)))
        }.onFailure { unsaved = true }
    }

    private fun toJson(c: Capture): JSONObject {
        fun game(g: Game?) = g?.let { JSONObject().put("id", it.id).put("title", it.title) } ?: JSONObject.NULL
        return JSONObject().put("top", c.top ?: JSONObject.NULL).put("bottom", c.bottom ?: JSONObject.NULL)
            .put("topGame", game(c.topGame)).put("bottomGame", game(c.bottomGame)).put("fps", c.fps).put("only", c.only ?: JSONObject.NULL)
            .apply { c.rects?.let { put("rects", rectsJson(it)) } }
    }

    private fun fromJson(o: JSONObject): Capture {
        fun pkg(k: String) = if (o.isNull(k)) null else o.getString(k)
        fun game(k: String) = o.optJSONObject(k)?.let { Game(it.getString("id"), it.getString("title")) }
        return Capture(
            pkg("top"), pkg("bottom"), game("topGame"), game("bottomGame"), o.optInt("fps"),
            if (o.isNull("only")) null else o.getString("only"), rectsOf(o),
        )
    }

    private fun rectsJson(r: Pair<Rect, Rect>) = JSONArray().apply {
        listOf(r.first, r.second).forEach { put(JSONArray().put(it.left).put(it.top).put(it.right).put(it.bottom)) }
    }

    /** The two screens' rectangles in [o], [NOWHERE] for one that is malformed, null when [o] has none. */
    private fun rectsOf(o: JSONObject): Pair<Rect, Rect>? {
        if (o.isNull("rects")) return null
        val a = o.optJSONArray("rects")?.takeIf { it.length() == 2 }
        fun rect(i: Int): Rect {
            val v = a?.optJSONArray(i)?.takeIf { it.length() == 4 } ?: return NOWHERE
            fun side(n: Int) = v.opt(n) as? Int ?: -1
            return Rect(side(0), side(1), side(2), side(3)).takeIf { it.left >= 0 && it.top >= 0 && it.width() > 0 && it.height() > 0 } ?: NOWHERE
        }
        return rect(0) to rect(1)
    }

    private fun parse(f: File): Capture? {
        val raw = when (f.extension.lowercase()) {
            "png" -> pngChunk(f)?.let { c -> c.copyOfRange(textStart(c) ?: return null, c.size - 4) }
            "mp4" -> mp4Box(f)?.let { it.copyOfRange(24, it.size) }
            else -> null
        } ?: return null
        return fromJson(JSONObject(String(raw)))
    }

    /**
     * Copies [src]'s record onto [dst] when [src] has one and [dst] has none. A [retimed] video drops the rate it was
     * recorded at, and a copy that shows one [screen] alone keeps only that screen's app and game. When what is left of
     * the screens is not known, [UNPLACED], both are dropped unless [src] shows a single screen. The two screens'
     * rectangles follow a copy that is the [whole] picture at another size; any other copy gets an empty list, so its
     * size alone never makes it a two-screen capture again.
     */
    fun carry(src: File, dst: File, retimed: Boolean, screen: String?, whole: Boolean) {
        val from = pixels(src)
        val to = pixels(dst)
        fun edited(json: ByteArray): ByteArray {
            val o = JSONObject(String(json))
            val moved = o.has("rects") && (from == null || from != to)
            if (!retimed && whole && !moved) return json
            val both = listOf("top", "bottom")
            val single = !o.isNull("only") || both.any { "_$it" in src.name }
            return o.apply {
                if (retimed) remove("fps")
                val gone = when (screen) {
                    null -> emptyList()
                    UNPLACED -> if (single) emptyList() else both
                    else -> both - screen
                }
                gone.forEach { put(it, JSONObject.NULL).put("${it}Game", JSONObject.NULL) }
                if (screen in both) put("only", screen)
                if (!whole) put("rects", JSONArray())
                else if (moved) {
                    val r = rectsOf(this)
                    if (r != null && from != null && to != null) put("rects", rectsJson(fitted(r, from, to))) else remove("rects")
                }
            }.toString().toByteArray()
        }
        when (src.extension.lowercase()) {
            "png" -> pngChunk(src)?.let { c ->
                val at = textStart(c) ?: return
                if (pngChunk(dst) == null) insertBeforeIend(dst, pngChunkOf(c.copyOfRange(4, at) + edited(c.copyOfRange(at, c.size - 4))))
            }
            "mp4" -> mp4Box(src)?.let { if (mp4Box(dst) == null) dst.appendBytes(mp4BoxOf(it, edited(it.copyOfRange(24, it.size)))) }
        }
    }

    /** The size in pixels of the PNG or MP4 [f], null when it cannot be read. */
    private fun pixels(f: File): Size? = runCatching {
        if (f.extension.equals("png", true)) RandomAccessFile(f, "r").use { r -> r.seek(16); Size(r.readInt(), r.readInt()) }
        else MediaMetadataRetriever().run {
            try {
                setDataSource(f.path)
                Size(extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt(), extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt())
            } finally { release() }
        }
    }.getOrNull()?.takeIf { it.width > 0 && it.height > 0 }

    /** The screens [r] of a picture [from] one size, where they lie once it is [to] another. */
    private fun fitted(r: Pair<Rect, Rect>, from: Size, to: Size): Pair<Rect, Rect> {
        val x = to.width / from.width.toFloat()
        val y = to.height / from.height.toFloat()
        fun scaled(v: Rect) = Rect((v.left * x).roundToInt(), (v.top * y).roundToInt(), (v.right * x).roundToInt(), (v.bottom * y).roundToInt())
        return scaled(r.first) to scaled(r.second)
    }

    /** Where the record's text starts in its [chunk], null when the text is compressed. */
    private fun textStart(chunk: ByteArray): Int? {
        var i = 8 + PNG_KEY.size + 1
        if (chunk[i] != 0.toByte()) return null
        i += 2
        repeat(2) { while (chunk[i] != 0.toByte()) i++; i++ }
        return i
    }

    /** A whole chunk around [body], its type followed by its data. */
    private fun pngChunkOf(body: ByteArray): ByteArray {
        val crc = CRC32().apply { update(body) }.value.toInt()
        return ByteBuffer.allocate(body.size + 8).putInt(body.size - 4).put(body).putInt(crc).array()
    }

    /** [box] with [json] in place of its own. */
    private fun mp4BoxOf(box: ByteArray, json: ByteArray): ByteArray =
        ByteBuffer.allocate(24 + json.size).putInt(24 + json.size).put(box, 4, 20).put(json).array()

    private fun tail(f: File, n: Int): ByteArray = RandomAccessFile(f, "r").use { r ->
        val len = minOf(r.length(), n.toLong()).toInt()
        ByteArray(len).also { r.seek(r.length() - len); r.readFully(it) }
    }

    private fun pngChunk(f: File): ByteArray? {
        val t = tail(f, PNG_TAIL)
        if (t.size < PNG_IEND.size || !t.copyOfRange(t.size - PNG_IEND.size, t.size).contentEquals(PNG_IEND)) return null
        val end = t.size - PNG_IEND.size
        var i = end - 12
        while (i >= 0) {
            if (t[i + 4] == 'i'.code.toByte() && t[i + 5] == 'T'.code.toByte() && t[i + 6] == 'X'.code.toByte() &&
                t[i + 7] == 't'.code.toByte() && i + 12 + ByteBuffer.wrap(t, i, 4).int == end &&
                t.copyOfRange(i + 8, i + 8 + PNG_KEY.size).contentEquals(PNG_KEY)
            ) return t.copyOfRange(i, end)
            i--
        }
        return null
    }

    /** The old end is overwritten last: until then [f] is a whole PNG with bytes after it. */
    private fun insertBeforeIend(f: File, chunk: ByteArray) {
        RandomAccessFile(f, "rw").use { r ->
            val end = r.length()
            r.seek(end)
            r.write((chunk + PNG_IEND).copyOfRange(PNG_IEND.size, chunk.size + PNG_IEND.size))
            r.seek(end - PNG_IEND.size)
            r.write(chunk, 0, PNG_IEND.size)
        }
    }

    private fun mp4Box(f: File): ByteArray? {
        RandomAccessFile(f, "r").use { r ->
            var at = 0L
            while (at + 8 <= r.length()) {
                r.seek(at)
                var size = r.readInt().toLong() and 0xFFFFFFFFL
                val type = ByteArray(4).also { r.readFully(it) }
                if (size == 1L) size = r.readLong()
                if (size < 8 || at + size > r.length()) return null
                if (at + size == r.length() && String(type) == "uuid" && size <= MAX_TAG) {
                    r.seek(at + 8)
                    val id = UUID(r.readLong(), r.readLong())
                    if (id != MP4_UUID) return null
                    return ByteArray(size.toInt()).also { r.seek(at); r.readFully(it) }
                }
                at += size
            }
        }
        return null
    }
}
