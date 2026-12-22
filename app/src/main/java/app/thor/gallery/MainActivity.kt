package app.thor.gallery

import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Permission(val settings: String, val reason: Int) {
    FILES(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, R.string.need_all_files),
    MEDIA(Settings.ACTION_REQUEST_MANAGE_MEDIA, R.string.need_media_management),
}

class MainActivity : PadActivity() {
    private var all by mutableStateOf<List<Media>?>(null)
    private var trash by mutableStateOf<List<Media>>(emptyList())
    private var missing by mutableStateOf<Permission?>(Permission.FILES)
    private var rows by mutableIntStateOf(3)
    private var albumCols by mutableIntStateOf(1)
    private var reload: Job? = null
    private val prefs by lazy { getSharedPreferences("ui", MODE_PRIVATE) }
    private val albumPrefs by lazy { AlbumPrefs.of(this) }
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = scheduleReload(400)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val picking = intent.action == Intent.ACTION_GET_CONTENT || intent.action == Intent.ACTION_PICK
        val wanted = if (!picking) emptyList() else
            (intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.filterNotNull() ?: listOfNotNull(intent.resolveType(contentResolver)))
                .map { if (it.startsWith("vnd.android.cursor.")) it.substringAfter('/') + "/*" else it }
        rows = prefs.getInt("rows", 3).coerceIn(MIN_ROWS, MAX_ROWS)
        albumCols = prefs.getInt("albumCols", 1).coerceIn(1, 2)
        contentResolver.registerContentObserver(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), true, observer)
        setContent {
            GalleryTheme {
                val need = missing
                if (need != null) PermissionScreen(stringResource(need.reason)) { openSettings(need.settings) }
                else {
                    val items = remember(all) { all?.filter { m -> wanted.isEmpty() || wanted.any { ClipDescription.compareMimeTypes(m.mime, it) } } }
                    GalleryScreen(
                        items, if (picking) null else trash, albumPrefs, rows, onRows = { rows = it; prefs.edit().putInt("rows", it).apply() },
                        albumCols, onAlbumCols = { albumCols = it; prefs.edit().putInt("albumCols", it).apply() },
                        onPick = if (picking) ::finishWithPick else null,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        missing = when {
            !Environment.isExternalStorageManager() -> Permission.FILES
            !MediaStore.canManageMedia(this) -> Permission.MEDIA
            else -> null
        }
        if (missing == null) scheduleReload(0)
    }

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(observer)
        super.onDestroy()
    }

    private fun scheduleReload(delayMs: Long) {
        reload?.cancel()
        reload = lifecycleScope.launch {
            delay(delayMs)
            val (items, trashed) = withContext(Dispatchers.IO) {
                FileOps.restore(this@MainActivity)
                MediaRepo.load(this@MainActivity) to MediaRepo.loadTrash(this@MainActivity)
            }
            all = items
            trash = trashed
            val (tagged, taggedTrash) = withContext(Dispatchers.IO) {
                CaptureTag.readAll(this@MainActivity, items + trashed)
                items.map(CaptureTag::attach) to trashed.map(CaptureTag::attach)
            }
            all = tagged
            trash = taggedTrash
        }
    }

    private fun openSettings(action: String) = startActivity(Intent(action, Uri.parse("package:$packageName")))

    private fun finishWithPick(m: Media) {
        setResult(RESULT_OK, Intent().setDataAndType(m.uri, m.mime).apply {
            clipData = ClipData.newRawUri(null, m.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
        finish()
    }
}
