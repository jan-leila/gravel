package com.anopticlabs.gravel.pkjs

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import co.touchlab.kermit.Logger
import coreapp.util.generated.resources.Res
import coreapp.util.generated.resources.webview_settings_download_failed
import coreapp.util.generated.resources.webview_settings_download_saved
import coreapp.util.generated.resources.webview_settings_download_too_large
import coreapp.util.generated.resources.webview_settings_download_unsupported
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import java.util.concurrent.atomic.AtomicReference

private val logger = Logger.withTag("SettingsPageDownloads")

/**
 * A [DownloadListener] for watchapp settings pages: a `data:` URL download (see
 * [parseDataUrlDownload] for the name and type it takes) opens the system "Save to" picker
 * and the decoded bytes are written where the user picks. Other schemes only get a Toast.
 *
 * WebView calls the listener on the main thread. The decoded file waits in memory while the
 * picker is up and is dropped if the activity is recreated meanwhile.
 */
@Composable
fun rememberSettingsPageDownloadListener(): DownloadListener {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved = stringResource(Res.string.webview_settings_download_saved)
    val failed = stringResource(Res.string.webview_settings_download_failed)
    val tooLarge = stringResource(Res.string.webview_settings_download_too_large)
    val unsupported = stringResource(Res.string.webview_settings_download_unsupported)
    val pending = remember { AtomicReference<DataUrlDownload?>(null) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val download = pending.getAndSet(null) ?: return@rememberLauncherForActivityResult
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) { writeTo(context, uri, download.bytes) }
            toast(context, if (ok) saved else failed)
        }
    }
    return remember(launcher) {
        DownloadListener { url, _, contentDisposition, _, _ ->
            if (!url.startsWith("data:", ignoreCase = true)) {
                logger.i { "Ignoring settings page download with scheme ${url.substringBefore(':')}" }
                toast(context, unsupported)
                return@DownloadListener
            }
            scope.launch {
                val parsed = withContext(Dispatchers.Default) {
                    parseDataUrlDownload(url, contentDisposition)
                }
                val download = when (parsed) {
                    is DataUrlParseResult.Success -> parsed.download
                    DataUrlParseResult.TooLarge -> return@launch toast(context, tooLarge)
                    DataUrlParseResult.Malformed, DataUrlParseResult.NotDataUrl ->
                        return@launch toast(context, failed)
                }
                // A short stand-in URL: guessFileName would otherwise decode the whole data: URL.
                val name = download.fileName ?: URLUtil.guessFileName("data:", null, download.mimeType)
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(download.mimeType)
                    .putExtra(Intent.EXTRA_TITLE, name)
                pending.set(download)
                try {
                    launcher.launch(intent)
                } catch (_: ActivityNotFoundException) {
                    pending.set(null)
                    toast(context, failed)
                }
            }
        }
    }
}

private fun writeTo(context: Context, uri: Uri, bytes: ByteArray): Boolean = try {
    context.contentResolver.openOutputStream(uri, "w")?.use { it.write(bytes) } != null
} catch (e: Exception) {
    logger.w(e) { "Could not write settings page download" }
    false
}

private fun toast(context: Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
