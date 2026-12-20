package app.thor.gallery

import android.app.LocaleManager
import android.os.LocaleList
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Dim = Color(0xFF9A9A9A)
private const val STORAGE_DOCS = "com.android.externalstorage.documents"
private const val CAPTURE_APP = "https://github.com/yizerah/thor-capture"

/** Full-screen settings over the gallery; the new-album folder is chosen in the system folder picker. */
@Composable
fun SettingsScreen(prefs: AlbumPrefs, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val links = LocalUriHandler.current
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val key = FileOps.keyOfTree(uri)
        if (key == null) Toast.makeText(ctx, R.string.folder_not_allowed, Toast.LENGTH_SHORT).show()
        else prefs.updateNewAlbumParent(key)
    }
    BackHandler(onBack = onClose)
    val pad = padLayer { e -> (e.keyCode == KeyEvent.KEYCODE_BUTTON_START).also { if (it && e.repeatCount == 0) onClose() } }
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Column(Modifier.fillMaxSize().background(Color(0xFF101010)).pointerInput(Unit) {}.then(pad)) {
            Row(Modifier.fillMaxWidth().height(52.dp).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.close), tint = Color.White) }
                Text(stringResource(R.string.settings), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    stringResource(R.string.capture_app_more),
                    Modifier.padding(start = 16.dp).clickable { runCatching { links.openUri(CAPTURE_APP) } }.padding(8.dp),
                    color = MaterialTheme.colorScheme.primary, fontSize = 14.sp, textDecoration = TextDecoration.Underline,
                )
            }
            Column(Modifier.padding(horizontal = 24.dp)) {
                Row(Modifier.fillMaxWidth().clickable { prefs.updateHideInAll(!prefs.hideInAll) }.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.hide_in_all), Modifier.weight(1f), color = Color.White, fontSize = 16.sp)
                    Spacer(Modifier.width(16.dp))
                    Switch(prefs.hideInAll, prefs::updateHideInAll)
                }
                HorizontalDivider(color = Color(0xFF2A2A2A))
                Row(Modifier.fillMaxWidth().clickable { prefs.updateSplitDual(!prefs.splitDual) }.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.split_dual), Modifier.weight(1f), color = Color.White, fontSize = 16.sp)
                    Spacer(Modifier.width(16.dp))
                    Switch(prefs.splitDual, prefs::updateSplitDual)
                }
                HorizontalDivider(color = Color(0xFF2A2A2A))
                Column(Modifier.fillMaxWidth().clickable { pickFolder.launch(initialUri(prefs.newAlbumParent)) }.padding(vertical = 16.dp)) {
                    Text(stringResource(R.string.new_album_place), color = Color.White, fontSize = 16.sp)
                    Text(placeName(prefs.newAlbumParent), color = Dim, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                    Text(stringResource(R.string.pick_folder_hint), color = Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                }
                HorizontalDivider(color = Color(0xFF2A2A2A))
                LanguageRow()
            }
        }
    }
}

/** The app's own language, kept by the system; choosing one restarts the screen in it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageRow() {
    val locales = LocalContext.current.getSystemService(LocaleManager::class.java)
    val chosen = locales.applicationLocales[0]?.language.orEmpty()
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.language), Modifier.weight(1f), color = Color.White, fontSize = 16.sp)
        listOf("" to stringResource(R.string.language_system), "ko" to "한국어", "en" to "English").forEach { (tag, label) ->
            FilterChip(tag == chosen, { locales.applicationLocales = LocaleList.forLanguageTags(tag) }, { Text(label) })
        }
    }
}

@Composable
private fun placeName(key: String): String {
    val rel = key.substringAfter(':').trimEnd('/')
    val volume = stringResource(if (key.substringBefore(':') == MediaStore.VOLUME_EXTERNAL_PRIMARY) R.string.internal_storage else R.string.sd_card)
    return if (rel.isEmpty()) volume else "$volume/$rel"
}

private fun initialUri(key: String) = DocumentsContract.buildDocumentUri(
    STORAGE_DOCS,
    key.substringBefore(':').let { if (it == MediaStore.VOLUME_EXTERNAL_PRIMARY) "primary" else it.uppercase() } + ":" + key.substringAfter(':').trimEnd('/'),
)
