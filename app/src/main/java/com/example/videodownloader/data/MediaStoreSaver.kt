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
        if (!source.exists()) {
            Log.w(TAG, "source file does not exist: ${source.absolutePath}")
            return null
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(context, source, displayName)
        } else {
            saveViaLegacyStorage(source, displayName)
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

    private fun saveViaLegacyStorage(source: File, displayName: String): String? {
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val folder = File(downloads, "Download Videos")
        if (!folder.exists() && !folder.mkdirs()) {
            Log.e(TAG, "Could not create ${folder.absolutePath}")
            return null
        }
        val target = File(folder, displayName)
        return try {
            source.inputStream().use { it.copyTo(target.outputStream()) }
            // Notify the gallery / file manager on this thread.
            MediaScannerConnection.scanFile(
                null,
                arrayOf(target.absolutePath),
                arrayOf(guessMime(displayName)),
            ) { _, _ -> /* fire-and-forget */ }
            displayName
        } catch (e: IOException) {
            Log.e(TAG, "Failed to copy ${source.absolutePath} -> ${target.absolutePath}: ${e.message}")
            null
        }
    }

    private fun guessMime(name: String): String =
        if (name.endsWith(".mp4", ignoreCase = true)) "video/mp4"
        else "application/octet-stream"
}
