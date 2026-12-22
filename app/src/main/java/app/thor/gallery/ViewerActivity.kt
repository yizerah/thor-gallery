package app.thor.gallery

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Opens a single photo or video handed over by another app (ACTION_VIEW). */
class ViewerActivity : PadActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: return finish()
        val type = intent.type
        val prefs = AlbumPrefs.of(this)
        setContent {
            GalleryTheme {
                val media by produceState<Media?>(null) {
                    value = withContext(Dispatchers.IO) {
                        FileOps.restore(this@ViewerActivity)
                        MediaRepo.fromUri(this@ViewerActivity, uri, type)
                    }
                }
                media?.let { Viewer(listOf(it), 0, prefs) { finish() } }
            }
        }
    }
}
