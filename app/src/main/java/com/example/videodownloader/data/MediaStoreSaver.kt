package com.example.videodownloader.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * Copies a finished download from the app's cache into the user-visible
 * `Download/Download Videos/` folder so it shows up in both the file
 * manager and the gallery (blueprint F4 + section 6.4).
 *
 *  - Android 10+ (API 29+): MediaStore Downloads collection, with
 *    `RELATIVE_PATH = "Download/Download Videos"` and `IS_PENDING` set to 1
 *    while writing, then cleared to 0 once the bytes are flushed.
 *  - Android 8–9 (API 26–28): write directly into the public Downloads
 *    directory (legacy storage), then run `MediaScannerConnection.scanFile`
 *    so the gallery picks it up.
 *
 * The folder is created automatically — MediaStore does that on 10+, and on
 * 8–9 we [`File.mkdirs`] on the target directory.
 */
object MediaStoreSaver {

    private const val TAG = "MediaStoreSaver"
    private const val REL_FOLDER = "Download/Download Videos"

    /**
     * @return the display name of the saved file (used by the UI to confirm
     *   "Saved in Download/Download Videos/<name>"), or `null` on failure.
     */
    fun saveToDownloads(
        context: Context,
        source: File,
        displayName: String = source.name,
    ): String? {
        if (!source.exists() || source.length() == 0L) {
            Log.w(TAG, "source file missing or empty: ${source.absolutePath}")
            return null
        }
        val cleanName = sanitizeFileName(displayName)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(context, source, cleanName)
        } else {
            saveViaLegacyStorage(context, source, cleanName)
        }
    }

    // --- Android 10+ -----------------------------------------------------

    private fun saveViaMediaStore(
        context: Context,
        source: File,
        displayName: String,
    ): String? {
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, guessMime(displayName))
            put(MediaStore.Downloads.RELATIVE_PATH, REL_FOLDER)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }

        val uri: Uri = resolver.insert(collection, values) ?: run {
            Log.e(TAG, "MediaStore.insert returned null for $displayName")
            return null
        }

        try {
            resolver.openOutputStream(uri, "w")?.use { out ->
                source.inputStream().use { it.copyTo(out) }
                out.flush()
            } ?: throw IOException("Could not open output stream for $uri")

            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: IOException) {
            Log.e(TAG, "Failed to write $displayName to MediaStore: ${e.message}")
            // Reclaim the dangling pending row.
            resolver.delete(uri, null, null)
            return null
        }
        return displayName
    }

    // --- Android 8–9 -----------------------------------------------------

    private fun saveViaLegacyStorage(
        context: Context,
        source: File,
        displayName: String,
    ): String? {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val folder = File(downloads, "Download Videos")
        if (!folder.exists() && !folder.mkdirs()) {
            Log.e(TAG, "Could not create ${folder.absolutePath}")
            return null
        }
        val target = uniqueTargetFile(folder, displayName)
        return try {
            source.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(target.absolutePath),
                arrayOf(guessMime(target.name)),
            ) { _, _ -> /* fire-and-forget */ }
            target.name
        } catch (e: IOException) {
            Log.e(TAG, "Failed to copy ${source.absolutePath} -> ${target.absolutePath}: ${e.message}")
            null
        }
    }

    private fun uniqueTargetFile(folder: File, displayName: String): File {
        var candidate = File(folder, displayName)
        if (!candidate.exists()) return candidate
        val dot = displayName.lastIndexOf('.')
        val stem = if (dot > 0) displayName.substring(0, dot) else displayName
        val ext = if (dot > 0) displayName.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(folder, "${stem}_$index$ext")
            index++
        }
        return candidate
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("""[\\/:*?"<>|]"""), "_").trim()
        return cleaned.ifBlank { "video_${System.currentTimeMillis()}.mp4" }
    }

    private fun guessMime(name: String): String = when {
        name.endsWith(".mp4", ignoreCase = true) -> "video/mp4"
        name.endsWith(".m4v", ignoreCase = true) -> "video/x-m4v"
        name.endsWith(".webm", ignoreCase = true) -> "video/webm"
        name.endsWith(".mkv", ignoreCase = true) -> "video/x-matroska"
        name.endsWith(".mov", ignoreCase = true) -> "video/quicktime"
        name.endsWith(".3gp", ignoreCase = true) -> "video/3gpp"
        name.endsWith(".m4a", ignoreCase = true) -> "audio/mp4"
        else -> "video/mp4"
    }
}
