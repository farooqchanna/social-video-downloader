package com.example.videodownloader

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.videodownloader.data.LinkValidator
import com.example.videodownloader.ui.DownloadScreen
import com.example.videodownloader.ui.DownloadViewModel
import com.example.videodownloader.ui.theme.VideoDownloaderTheme
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Single-activity host for the Compose UI.
 *
 * Two extra things live here on purpose:
 *
 *  - **Permission requests**: POST_NOTIFICATIONS on Android 13+ and
 *    WRITE_EXTERNAL_STORAGE on Android 8–9. Downloads still work if either
 *    is denied.
 *  - **Clipboard auto-detection (F2)**: the manifest has
 *    `configChanges="orientation|..."` so rotation does not restart the
 *    activity and therefore does not restart a download; we read the
 *    clipboard in [onWindowFocusChanged], which Android 10+ allows only
 *    while the window is focused — exactly the case here.
 */
class MainActivity : ComponentActivity() {

    private val viewModel: DownloadViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* granted or not — downloading still works either way */ }

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* granted or not — MediaStore path on 10+ doesn't need it */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestRequiredPermissions()

        setContent {
            VideoDownloaderTheme {
                DownloadScreen(viewModel = viewModel)
            }
        }

        // Surface engine-update results as a toast.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.engineMessage.collectLatest { msg ->
                    if (!msg.isNullOrBlank()) {
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                        viewModel.consumeEngineMessage()
                    }
                }
            }
        }
    }

    private fun requestRequiredPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.O..Build.VERSION_CODES.P) {
            val granted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    /**
     * F2: when we gain focus, peek at the clipboard. Android 10+ restricts
     * background clipboard reads, so doing it here (in focus) is the only
     * allowed place. We hand the link to the ViewModel, which deduplicates
     * against the last-handled link and decides whether to auto-download.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val clip = (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.primaryClip ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).coerceToText(this).toString().trim()
        val url = LinkValidator.extractUrl(text) ?: return
        if (LinkValidator.isSupportedUrl(url)) viewModel.onClipboardLink(url)
    }
}
