package app.thor.gallery

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext

/** MediaProvider's own cached thumbnails, two sizes, kept in a memory LRU. */
object Thumbs {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val io = Dispatchers.IO.limitedParallelism(4)
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    private fun bucket(px: Int) = if (px <= 256) 256 else 512
    private fun key(m: Media, px: Int) = "${m.uri}:${m.version}:${bucket(px)}"

    fun cached(m: Media, px: Int): Bitmap? = cache.get(key(m, px))

    suspend fun get(ctx: Context, m: Media, px: Int): Bitmap? {
        cached(m, px)?.let { return it }
        val size = bucket(px)
        return withContext(io) {
            runCatching { ctx.contentResolver.loadThumbnail(m.uri, Size(size, size), null) }.getOrNull()
        }?.also { cache.put(key(m, px), it) }
    }
}

@Composable
fun Thumb(m: Media, px: Int, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Crop, badge: Boolean = true) {
    val ctx = LocalContext.current
    val bmp by produceState<ImageBitmap?>((Thumbs.cached(m, px) ?: Thumbs.cached(m, 256))?.asImageBitmap(), m.uri, m.version, px > 256) {
        value = Thumbs.get(ctx, m, px)?.asImageBitmap()
    }
    Box(modifier) {
        bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = contentScale) }
        if (badge && m.isVideo) Row(
            Modifier.align(Alignment.BottomEnd).padding(4.dp)
                .background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(14.dp))
            Text(formatDuration(m.durationMs), color = Color.White, fontSize = 11.sp)
        }
    }
}
