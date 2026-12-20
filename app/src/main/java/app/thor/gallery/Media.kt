package app.thor.gallery

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.OpenableColumns
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

data class Media(
    val uri: Uri,
    val name: String,
    val path: String?,
    val volume: String,
    val relativePath: String,
    val dateMs: Long,
    val version: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val mime: String,
    val owner: String?,
    val expiresSec: Long = 0,
    val capture: Capture? = null,
) {
    val isVideo get() = mime.startsWith("video/")
    val albumKey get() = "$volume:$relativePath"
}

data class Album(val key: String, val name: String, val location: String, val items: List<Media>)

object MediaRepo {
    private val projection = arrayOf(
        FileColumns._ID, FileColumns.DISPLAY_NAME, FileColumns.DATA, FileColumns.VOLUME_NAME,
        FileColumns.RELATIVE_PATH, FileColumns.DATE_TAKEN, FileColumns.DATE_MODIFIED, FileColumns.SIZE,
        FileColumns.WIDTH, FileColumns.HEIGHT, FileColumns.DURATION, FileColumns.MIME_TYPE,
        FileColumns.OWNER_PACKAGE_NAME, FileColumns.MEDIA_TYPE, FileColumns.DATE_EXPIRES, FileColumns.GENERATION_MODIFIED,
    )
    private const val MEDIA_ONLY =
        "${FileColumns.MEDIA_TYPE} IN (${FileColumns.MEDIA_TYPE_IMAGE},${FileColumns.MEDIA_TYPE_VIDEO})"

    fun load(ctx: Context): List<Media> {
        val out = query(ctx, MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), MEDIA_ONLY)
        return out.sortedWith(compareByDescending<Media> { it.dateMs }.thenByDescending { it.uri.lastPathSegment?.toLongOrNull() })
    }

    /** Items in the system trash, the soonest to be deleted last. */
    fun loadTrash(ctx: Context): List<Media> =
        query(ctx, MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), MEDIA_ONLY, trashed = true).sortedByDescending { it.expiresSec }

    fun albums(ctx: Context, items: List<Media>): List<Album> = items.groupBy { it.albumKey }.map { (key, list) -> album(ctx, key, list) }

    /** Captures with the app and game on the screen they show: `_bottom` files by the bottom screen, the rest by the top. */
    private fun captured(items: List<Media>): List<Triple<String, Game?, Media>> = items.mapNotNull { m ->
        val c = m.capture ?: return@mapNotNull null
        val bottom = c.only == "bottom" || "_bottom" in m.name
        val pkg = (if (bottom) c.bottom else c.top) ?: return@mapNotNull null
        Triple(pkg, if (bottom) c.bottomGame else c.topGame, m)
    }

    fun apps(items: List<Media>, appName: (String) -> String): List<Album> = captured(items)
        .groupBy { it.first }
        .map { (pkg, list) -> Album(APP_KEY + pkg, appName(pkg), appName(pkg), list.map { it.third }) }

    fun games(items: List<Media>, appName: (String) -> String): List<Album> = captured(items)
        .mapNotNull { (pkg, game, m) -> game?.let { Triple(pkg, it, m) } }
        .groupBy { (pkg, game, _) -> GAME_KEY + pkg + "/" + game.id }
        .map { (key, list) ->
            val (pkg, game, _) = list.first()
            Album(key, game.title, appName(pkg), list.map { it.third })
        }

    fun album(ctx: Context, key: String, items: List<Media>): Album {
        val rel = key.substringAfter(':').trimEnd('/')
        val sd = if (key.substringBefore(':') != MediaStore.VOLUME_EXTERNAL_PRIMARY) ctx.getString(R.string.sd_card) + "/" else ""
        return Album(key, rel.substringAfterLast('/').ifEmpty { ctx.getString(R.string.top_folder) }, sd + rel.ifEmpty { "/" }, items)
    }

    /** Media opened by another app: MediaStore metadata when the uri, or the document it names, is in MediaStore, else the basics. */
    fun fromUri(ctx: Context, uri: Uri, type: String?): Media {
        val stored = if (uri.authority == MediaStore.AUTHORITY) uri else runCatching { MediaStore.getMediaUri(ctx, uri) }.getOrNull()
        if (stored != null) runCatching {
            val files = MediaStore.Files.getContentUri(MediaStore.getVolumeName(stored), ContentUris.parseId(stored))
            query(ctx, files, MEDIA_ONLY).firstOrNull()?.let { CaptureTag.read(it); return CaptureTag.attach(it) }
        }
        var name = uri.lastPathSegment ?: ""
        var size = 0L
        if (uri.scheme == "content") runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) { name = it.getString(0) ?: name; size = it.getLong(1) }
            }
        }
        val mime = type?.takeIf { '*' !in it } ?: ctx.contentResolver.getType(uri) ?: type?.takeIf { it.startsWith("video/") } ?: "image/*"
        val duration = if (!mime.startsWith("video/")) 0L else runCatching {
            MediaMetadataRetriever().use { it.setDataSource(ctx, uri); it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() }
        }.getOrNull() ?: 0L
        return Media(uri, name, uri.path.takeIf { uri.scheme == "file" }, "", "", 0, 0, size, 0, 0, duration, mime, null)
    }

    private fun query(ctx: Context, uri: Uri, selection: String?, trashed: Boolean = false): List<Media> {
        CaptureTag.restore(ctx)
        val out = ArrayList<Media>()
        val args = Bundle().apply {
            selection?.let { putString(ContentResolver.QUERY_ARG_SQL_SELECTION, it) }
            if (trashed) putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
        }
        ctx.contentResolver.query(uri, projection, args, null)?.use { c ->
            val col = projection.associateWith { c.getColumnIndexOrThrow(it) }
            while (c.moveToNext()) out += CaptureTag.attach(read(c, col))
        }
        return out
    }

    private fun read(c: Cursor, col: Map<String, Int>): Media {
        fun s(name: String) = c.getString(col.getValue(name))
        fun l(name: String) = c.getLong(col.getValue(name))
        val id = l(FileColumns._ID)
        val volume = s(FileColumns.VOLUME_NAME) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
        val video = c.getInt(col.getValue(FileColumns.MEDIA_TYPE)) == FileColumns.MEDIA_TYPE_VIDEO
        val base = if (video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
        val taken = l(FileColumns.DATE_TAKEN)
        val modified = l(FileColumns.DATE_MODIFIED)
        val name = s(FileColumns.DISPLAY_NAME) ?: ""
        val path = s(FileColumns.DATA)
        val version = l(FileColumns.GENERATION_MODIFIED)
        return Media(
            uri = ContentUris.withAppendedId(base, id),
            name = name,
            path = path,
            volume = volume,
            relativePath = s(FileColumns.RELATIVE_PATH) ?: "",
            dateMs = if (taken > 0) taken else modified * 1000,
            version = version,
            size = l(FileColumns.SIZE),
            width = c.getInt(col.getValue(FileColumns.WIDTH)),
            height = c.getInt(col.getValue(FileColumns.HEIGHT)),
            durationMs = l(FileColumns.DURATION),
            mime = s(FileColumns.MIME_TYPE) ?: if (video) "video/*" else "image/*",
            owner = s(FileColumns.OWNER_PACKAGE_NAME),
            expiresSec = l(FileColumns.DATE_EXPIRES),
        )
    }
}

const val APP_KEY = "#app:"
const val GAME_KEY = "#game:"

fun appName(ctx: Context, pkg: String): String = runCatching {
    ctx.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() }
}.getOrDefault(pkg)

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.2f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
    bytes >= 1L shl 10 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

/** Bytes of the samples between two positions, about the size of a cut that keeps the original frames. */
fun sampleBytes(ctx: Context, uri: Uri, fromMs: Long, toMs: Long): Long? = runCatching {
    val x = MediaExtractor()
    try {
        x.setDataSource(ctx, uri, null)
        repeat(x.trackCount) { x.selectTrack(it) }
        x.seekTo(fromMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        var bytes = 0L
        while (x.sampleTime in 0..toMs * 1000) {
            if (x.sampleTime >= fromMs * 1000) bytes += x.sampleSize
            x.advance()
        }
        bytes
    } finally {
        x.release()
    }
}.getOrNull()

/** Average frames per second of a video, 0 when it cannot be read. */
fun frameRate(ctx: Context, uri: Uri): Int = runCatching {
    MediaMetadataRetriever().use { r ->
        r.setDataSource(ctx, uri)
        val frames = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)!!.toLong()
        (frames * 1000f / r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()).roundToInt()
    }
}.getOrDefault(0)

fun formatDuration(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun formatDate(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date(ms))
