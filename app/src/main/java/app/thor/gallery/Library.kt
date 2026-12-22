package app.thor.gallery

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File

const val TRASH_KEY = "#trash"

private val CAPTURE_FOLDERS = setOf("Pictures/Screenshots/", "Movies/")

fun isCaptureFolder(key: String) = key.removePrefix("${MediaStore.VOLUME_EXTERNAL_PRIMARY}:") in CAPTURE_FOLDERS

/** What the app keeps about albums: hidden ones, their order, albums made here (shown even when empty), chosen covers, and the settings. */
class AlbumPrefs private constructor(private val prefs: SharedPreferences) {
    companion object {
        private var shared: AlbumPrefs? = null

        /** The one instance, so that screens never save over each other with what they read earlier. */
        fun of(ctx: Context) = shared ?: AlbumPrefs(ctx.applicationContext.getSharedPreferences("ui", Context.MODE_PRIVATE)).also { shared = it }
    }

    var hidden by mutableStateOf(prefs.getStringSet("hidden", null).orEmpty().toSet())
        private set
    var order by mutableStateOf(prefs.getString("order", null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty())
        private set
    var created by mutableStateOf(prefs.getStringSet("created", null).orEmpty().toSet())
        private set
    var hideInAll by mutableStateOf(prefs.getBoolean("hideInAll", true))
        private set
    var splitDual by mutableStateOf(prefs.getBoolean("splitDual", true))
        private set
    var covers by mutableStateOf(
        prefs.getString("covers", null)?.lines()?.mapNotNull { it.split('\t').takeIf { p -> p.size == 2 }?.let { (k, v) -> k to v } }?.toMap().orEmpty(),
    )
        private set
    /** Album key of the folder new albums are made in. */
    var newAlbumParent by mutableStateOf(prefs.getString("newAlbumParent", null) ?: FileOps.albumKey(MediaStore.VOLUME_EXTERNAL_PRIMARY, "DCIM/"))
        private set

    fun setHidden(key: String, hide: Boolean) { hidden = if (hide) hidden + key else hidden - key; save() }
    fun reorder(keys: List<String>) { order = keys; save() }
    fun addCreated(key: String) { created = created + key; save() }
    fun updateHideInAll(on: Boolean) { hideInAll = on; save() }
    fun updateSplitDual(on: Boolean) { splitDual = on; save() }
    fun updateNewAlbumParent(key: String) { newAlbumParent = key; save() }
    fun setCover(key: String, uri: Uri?) { covers = if (uri == null) covers - key else covers + (key to uri.toString()); save() }

    fun forgetCreated(gone: Collection<String>) { if (gone.isNotEmpty()) { created = created - gone.toSet(); save() } }

    /** Drops everything kept about a deleted album. */
    fun forget(key: String) { hidden = hidden - key; order = order - key; created = created - key; covers = covers - key; save() }

    fun renamed(old: String, new: String) {
        fun swap(k: String) = if (k.startsWith(old)) new + k.removePrefix(old) else k
        hidden = hidden.map(::swap).toSet(); order = order.map(::swap); created = created.map(::swap).toSet()
        covers = covers.mapKeys { swap(it.key) }
        newAlbumParent = swap(newAlbumParent)
        save()
    }

    private fun save() = prefs.edit().putStringSet("hidden", hidden).putString("order", order.joinToString("\n"))
        .putStringSet("created", created).putBoolean("hideInAll", hideInAll).putBoolean("splitDual", splitDual).putString("newAlbumParent", newAlbumParent)
        .putString("covers", covers.entries.joinToString("\n") { "${it.key}\t${it.value}" }).apply()
}

/** File work done with all-files access; MediaProvider follows these changes through the storage it serves. */
object FileOps {
    /** Ends the name of the file that says when the original beside it was last changed and where it belongs. */
    private const val PLACE = ".place"

    fun albumKey(volume: String, rel: String) = "$volume:$rel"

    fun dirOf(ctx: Context, key: String): File? {
        val storage = ctx.getSystemService(StorageManager::class.java)
        val root = runCatching { storage.getStorageVolume(MediaStore.Files.getContentUri(key.substringBefore(':')))?.directory }.getOrNull() ?: return null
        return File(root, key.substringAfter(':'))
    }

    /** Returns how many files were copied (or moved) into the album [key]. */
    fun transfer(ctx: Context, items: List<Media>, key: String, move: Boolean): Int {
        val dir = dirOf(ctx, key) ?: return 0
        dir.mkdirs()
        val touched = ArrayList<String>()
        var done = 0
        for (m in items) {
            val src = m.path?.let(::File)?.takeIf { it.isFile } ?: continue
            if (src.parentFile == dir) continue
            val dst = free(dir, src.name)
            val ok = if (move && src.renameTo(dst)) true else if (copy(src, dst)) {
                dst.setLastModified(src.lastModified())
                !move || src.delete()
            } else {
                dst.delete()
                false
            }
            if (ok) { done++; touched += dst.path; if (move) touched += src.path }
        }
        scan(ctx, touched)
        return done
    }

    /** Renames the album's real folder; returns the new album key, or null when it can't. */
    fun rename(ctx: Context, key: String, name: String): String? {
        val dir = dirOf(ctx, key) ?: return null
        val rel = key.substringAfter(':').trimEnd('/')
        if (rel.isEmpty() || !validName(name)) return null
        val target = File(dir.parentFile, name)
        if (target.exists() || !dir.renameTo(target)) return null
        scan(ctx, listOf(target.path))
        return albumKey(key.substringBefore(':'), rel.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } + "$name/")
    }

    /** Makes the folder for a new album inside the folder [parent] (an album key); returns its key, or null. */
    fun create(ctx: Context, parent: String, name: String): String? {
        if (!validName(name)) return null
        val key = albumKey(parent.substringBefore(':'), parent.substringAfter(':') + "$name/")
        val dir = dirOf(ctx, key) ?: return null
        return key.takeIf { dir.isDirectory || dir.mkdirs() }
    }

    /** The album key of a folder chosen in the system folder picker, or null when it is not on a storage volume. */
    fun keyOfTree(uri: Uri): String? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val id = DocumentsContract.getTreeDocumentId(uri)
        val volume = id.substringBefore(':').let { if (it == "primary") MediaStore.VOLUME_EXTERNAL_PRIMARY else it.lowercase() }
        return albumKey(volume, id.substringAfter(':', "").trim('/').let { if (it.isEmpty()) "" else "$it/" })
    }

    /** Writes the edited file [made] over [src], or next to it as a copy; keeps [src]'s time. Returns the file written, or null. */
    fun placeEdit(ctx: Context, src: File, made: File, overwrite: Boolean): File? {
        val dst = if (overwrite) src else free(src.parentFile ?: return null, src.name)
        val time = src.lastModified()
        val ok = if (overwrite) replace(ctx, dst, made) else copy(made, dst).also { if (!it) dst.delete() }
        made.delete()
        if (overwrite || ok) {
            dst.setLastModified(time)
            scan(ctx, listOf(dst.path))
        }
        return dst.takeIf { ok }
    }

    /** Writes [from] over [dst] in place, which keeps its MediaStore row. The original waits in [unfinished] until that is done. */
    @Synchronized
    private fun replace(ctx: Context, dst: File, from: File): Boolean {
        restore(ctx)
        if (unfinished(ctx).listFiles().orEmpty().any { it.name.endsWith(PLACE) && it.readText().substringAfter(' ') == dst.path }) return false
        val original = runCatching { File.createTempFile("original", null, unfinished(ctx)) }.getOrNull() ?: return false
        if (!copy(dst, original) || !write("${dst.lastModified()} ${dst.path}", File(original.path + PLACE))) { forget(original); return false }
        val ok = copy(from, dst)
        if (ok || copy(original, dst)) forget(original)
        return ok
    }

    /** Puts back the originals of overwrites that never finished. One on storage that is not there now waits for it. */
    @Synchronized
    fun restore(ctx: Context) {
        if (!Environment.isExternalStorageManager()) return
        for (original in unfinished(ctx).listFiles().orEmpty().filterNot { it.name.endsWith(PLACE) }) {
            val place = File(original.path + PLACE).takeIf { it.exists() }?.readText().orEmpty()
            if (place.isNotEmpty()) {
                val dst = File(place.substringAfter(' '))
                if (Environment.getExternalStorageState(dst) != Environment.MEDIA_MOUNTED) continue
                dst.parentFile?.mkdirs()
                if (!copy(original, dst)) continue
                dst.setLastModified(place.substringBefore(' ').toLong())
                scan(ctx, listOf(dst.path))
            }
            forget(original)
        }
    }

    /** Emptied before it is deleted: a power cut can bring back a deleted file, and an empty place restores nothing. */
    private fun forget(original: File) {
        val place = File(original.path + PLACE)
        if (place.exists()) write("", place)
        original.delete()
        place.delete()
    }

    private fun unfinished(ctx: Context) = File(ctx.noBackupFilesDir, "unfinished").apply { mkdirs() }

    private fun write(text: String, to: File) = runCatching { to.outputStream().use { it.write(text.toByteArray()); it.fd.sync() } }.isSuccess

    private fun copy(from: File, to: File) = runCatching { from.inputStream().use { i -> to.outputStream().use { o -> i.copyTo(o); o.fd.sync() } } }.isSuccess

    /** Removes the album's folder only when nothing is left in it. */
    fun removeIfEmpty(ctx: Context, key: String) { dirOf(ctx, key)?.takeIf { it.list()?.isEmpty() == true }?.delete() }

    private fun validName(name: String) = name.isNotBlank() && '/' !in name && !name.startsWith('.')

    private fun free(dir: File, name: String): File {
        val stem = name.substringBeforeLast('.')
        val ext = name.substring(stem.length)
        return File(dir, name).takeUnless { it.exists() }
            ?: generateSequence(1) { it + 1 }.map { File(dir, "$stem ($it)$ext") }.first { !it.exists() }
    }

    private fun scan(ctx: Context, paths: List<String>) {
        if (paths.isNotEmpty()) MediaScannerConnection.scanFile(ctx, paths.toTypedArray(), null, null)
    }
}
