package com.example.videodownloader.data

import android.content.Context
import android.util.Log
import com.example.videodownloader.model.DownloadError
import com.example.videodownloader.model.DownloadState
import com.example.videodownloader.model.toDownloadError
import com.example.videodownloader.model.tag
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Wraps the youtubedl-android engine and exposes download state as a
 * singleton [StateFlow] so the foreground service and the UI ViewModel can
 * both observe the same source of truth without a binder dance.
 *
 * The engine API used here (verified against the 0.18.x source of the
 * junkfood02 fork):
 *
 *   YoutubeDL.getInstance().init(context)
 *   YoutubeDL.getInstance().version(context): String?
 *   YoutubeDL.getInstance().execute(request, processId, callback): YoutubeDLResponse
 *   YoutubeDL.getInstance().destroyProcessById(processId)
 *   YoutubeDL.getInstance().updateYoutubeDL(context, UpdateChannel.STABLE): UpdateStatus?
 *   YoutubeDLRequest(url).addOption("-o", path)
 *   YoutubeDLResponse.exitCode / .out / .err
 *
 * `execute` is **blocking** and is invoked on [Dispatchers.IO]; progress is
 * delivered through its callback, which we forward into [_state].
 */
object DownloadRepository {

    private const val TAG = "DownloadRepository"

    // yt-dlp format string from blueprint section 6.3.
    private const val FORMAT =
        "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b"

    // A supervisor scope so a single failed download doesn't cancel the
    // whole repository.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    @Volatile
    private var currentProcessId: String? = null

    @Volatile
    private var initialized = false

    /** True while the engine is running a download. */
    fun isBusy(): Boolean = _state.value.let { s ->
        s is DownloadState.Fetching ||
            s is DownloadState.Downloading ||
            s is DownloadState.Saving
    }

    /**
     * Reset terminal UI state (Success / Error) back to Idle. Safe to call
     * any time; ignored if a download is in flight.
     */
    fun resetState() {
        if (!isBusy()) _state.value = DownloadState.Idle
    }

    /**
     * One-shot engine + ffmpeg init, off the main thread. Safe to call
     * multiple times — only the first call does work.
     */
    fun initEngine(context: Context) {
        if (initialized) return
        scope.launch {
            try {
                YoutubeDL.getInstance().init(context)
                FFmpeg.getInstance().init(context)
                initialized = true
                val ver = runCatching { YoutubeDL.getInstance().version(context) }
                    .getOrNull() ?: "(unknown)"
                Log.i(TAG, "yt-dlp engine ready, version=$ver")
            } catch (e: Exception) {
                Log.e(TAG, "engine init failed: ${e.tag()}")
            }
        }
    }

    /** Engine version string (for the diagnostics menu). */
    suspend fun engineVersion(context: Context): String =
        withContext(Dispatchers.IO) {
            runCatching { YoutubeDL.getInstance().version(context) }
                .getOrNull() ?: "(unavailable)"
        }

    /**
     * Kick off a download. Returns `false` immediately if a download is
     * already in flight ("Please wait for the current download"); the
     * caller is expected to have checked this already.
     */
    fun startDownload(context: Context, url: String): Boolean {
        if (isBusy()) {
            _state.value = DownloadState.Error("Please wait for the current download")
            return false
        }
        val processId = UUID.randomUUID().toString()
        currentProcessId = processId
        _state.value = DownloadState.Fetching(url)

        val appContext = context.applicationContext
        scope.launch { runDownload(appContext, url, processId) }
        return true
    }

    /** Cancel the in-flight download (if any). Returns to Idle. */
    fun cancel() {
        val pid = currentProcessId ?: return
        runCatching { YoutubeDL.getInstance().destroyProcessById(pid) }
            .onFailure { Log.w(TAG, "destroyProcessById failed: ${it.tag()}") }
        // The execute() call will throw CanceledException; the runDownload
        // finally block does the rest.
        _state.value = DownloadState.Idle
    }

    /**
     * Trigger a stable-channel engine update. Blueprint: never during a
     * download. Returns a short status string for the UI.
     */
    suspend fun updateEngine(context: Context): String = withContext(Dispatchers.IO) {
        if (isBusy()) {
            return@withContext "Cannot update while a download is running"
        }
        try {
            val status = YoutubeDL.getInstance()
                .updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE)
            val msg = when (status) {
                YoutubeDL.UpdateStatus.DONE -> "Engine updated"
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Engine already up to date"
                null -> "Update failed — keeping installed version"
            }
            Log.i(TAG, "updateYoutubeDL: $msg")
            msg
        } catch (e: YoutubeDLException) {
            Log.w(TAG, "updateYoutubeDL failed: ${e.tag()}")
            "Update failed — keeping installed version"
        }
    }

    // ------------------------------------------------------------------ //

    private suspend fun runDownload(context: Context, url: String, processId: String) {
        var tempDir: File? = null
        try {
            tempDir = File(context.cacheDir, "dl_${processId}").apply { mkdirs() }

            val request = YoutubeDLRequest(url).apply {
                addOption("-f", FORMAT)
                addOption("--merge-output-format", "mp4")
                addOption("--no-playlist")
                addOption("-o", "${tempDir.absolutePath}/%(extractor)s_%(id)s.%(ext)s")
            }

            _state.value = DownloadState.Downloading(percent = 0, status = "Starting…")

            val response: YoutubeDLResponse = YoutubeDL.getInstance()
                .execute(request, processId) { progress, _, line ->
                    val pct = progress.coerceIn(0f, 100f).roundToInt()
                    _state.value = DownloadState.Downloading(
                        percent = pct,
                        status = line.ifBlank { "Downloading…" },
                    )
                }

            if (response.exitCode != 0) {
                // yt-dlp ran but failed — map its stderr to a friendly error.
                throw mapEngineError(response)
            }

            // Move to Saving, then hand off to MediaStore.
            _state.value = DownloadState.Saving()
            val savedName = withContext(Dispatchers.IO) {
                val out = findOutputFile(tempDir)
                    ?: throw IOException("yt-dlp produced no output file")
                MediaStoreSaver.saveToDownloads(context, out, out.name)
            }
            if (savedName == null) {
                _state.value = DownloadError.Generic.toState()
            } else {
                _state.value = DownloadState.Success(
                    displayName = savedName,
                    relativePath = "Download/Download Videos",
                )
            }
        } catch (e: com.yausername.youtubedl_android.YoutubeDL.CanceledException) {
            Log.i(TAG, "download cancelled by user: $url")
            // Blueprint: Cancel returns to Idle.
            _state.value = DownloadState.Idle
        } catch (e: InterruptedException) {
            Log.i(TAG, "download interrupted: $url")
            _state.value = DownloadState.Idle
        } catch (e: Throwable) {
            Log.e(TAG, "download failed: ${e.tag()}")
            _state.value = e.toDownloadError().toState()
        } finally {
            currentProcessId = null
            tempDir?.let { dir ->
                runCatching { dir.deleteRecursively() }
                    .onFailure { Log.w(TAG, "temp cleanup failed: ${it.tag()}") }
            }
        }
    }

    /** Pick the largest file in the temp dir; yt-dlp merges to .mp4 by name. */
    private fun findOutputFile(tempDir: File): File? =
        tempDir.listFiles()?.maxByOrNull { it.length() }

    /**
     * Map a non-zero-exit yt-dlp response to an exception with a message
     * that [toDownloadError] can pattern-match. We use the stderr text,
     * which yt-dlp populates with the real reason ("login required",
     * "no video formats", "HTTPError 404", etc.).
     */
    private fun mapEngineError(response: YoutubeDLResponse): Throwable {
        val stderr = response.err?.trim().orEmpty()
        val stdout = response.out?.trim().orEmpty()
        val combined = if (stderr.isNotEmpty()) stderr else stdout
        return IOException(combined.ifBlank { "yt-dlp exited with code ${response.exitCode}" })
    }
}
