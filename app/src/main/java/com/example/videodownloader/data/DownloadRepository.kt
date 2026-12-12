package com.example.videodownloader.data

import android.content.Context
import android.util.Log
import com.example.videodownloader.model.DownloadError
import com.example.videodownloader.model.DownloadState
import com.example.videodownloader.model.conciseDetail
import com.example.videodownloader.model.tag
import com.example.videodownloader.model.toDownloadError
import com.example.videodownloader.util.NetworkUtil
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt

/**
 * Coordinates the on-device `yt-dlp` + `FFmpeg` engine and the native Kotlin
 * [FallbackExtractor], exposing download state and engine diagnostics as
 * singleton [StateFlow]s shared by [com.example.videodownloader.service.DownloadService]
 * and [com.example.videodownloader.ui.DownloadViewModel].
 */
object DownloadRepository {

    private const val TAG = "DownloadRepository"

    private const val FORMAT_MERGED =
        "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b"
    private const val FORMAT_SINGLE =
        "b[ext=mp4]/b"

    private const val CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private const val ONE_HOUR_MS = 60L * 60L * 1000L
    private const val ONE_DAY_MS = 24L * ONE_HOUR_MS

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initMutex = Mutex()
    private val updateMutex = Mutex()

    private val _state = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    private val _engineVersion = MutableStateFlow("initializing…")
    val engineVersion: StateFlow<String> = _engineVersion.asStateFlow()

    private val _isUpdatingEngine = MutableStateFlow(false)
    val isUpdatingEngine: StateFlow<Boolean> = _isUpdatingEngine.asStateFlow()

    @Volatile
    private var currentProcessId: String? = null

    @Volatile
    private var cancelledByUser = false

    @Volatile
    private var ytDlReady = false

    @Volatile
    private var ffmpegReady = false

    @Volatile
    private var lastInitError: Throwable? = null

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
     * Fire-and-forget startup initialisation + daily background update check.
     * Safe to call multiple times.
     */
    fun initEngine(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            val ready = ensureInitialized(appContext)
            if (ready) {
                maybeAutoUpdateEngine(appContext)
            }
        }
    }

    /**
     * Thread-safe, retryable engine initialization. Always awaited before any
     * download or update call so `execute()` never races startup unpacking.
     */
    suspend fun ensureInitialized(context: Context): Boolean = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        initMutex.withLock {
            if (!ytDlReady) {
                try {
                    YoutubeDL.getInstance().init(appContext)
                    ytDlReady = true
                    lastInitError = null
                } catch (e: Throwable) {
                    lastInitError = e
                    Log.e(TAG, "YoutubeDL init failed: ${e.tag()}")
                }
            }
            if (ytDlReady && !ffmpegReady) {
                try {
                    FFmpeg.getInstance().init(appContext)
                    ffmpegReady = true
                } catch (e: Throwable) {
                    // Non-fatal: single-stream MP4s can still be downloaded without FFmpeg.
                    Log.w(TAG, "FFmpeg init failed (single-stream fallback active): ${e.tag()}")
                }
            }
            if (ytDlReady) {
                val ver = runCatching { YoutubeDL.getInstance().version(appContext) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: "installed"
                _engineVersion.value = ver
                Log.i(TAG, "yt-dlp ready, version=$ver, ffmpeg=$ffmpegReady")
            } else {
                _engineVersion.value = "fallback-only"
            }
            ytDlReady
        }
    }

    /** Engine version string (for diagnostics). */
    suspend fun engineVersion(context: Context): String = withContext(Dispatchers.IO) {
        ensureInitialized(context)
        _engineVersion.value
    }

    /**
     * Kick off a download. Returns `false` immediately if a download is
     * already in flight without disturbing the active download's state.
     */
    fun startDownload(context: Context, url: String): Boolean {
        if (isBusy()) {
            Log.w(TAG, "Ignoring startDownload while another download is active")
            return false
        }
        val processId = UUID.randomUUID().toString()
        cancelledByUser = false
        currentProcessId = processId
        _state.value = DownloadState.Fetching(url)

        val appContext = context.applicationContext
        scope.launch { runDownload(appContext, url, processId) }
        return true
    }

    /** Cancel the in-flight download (if any). Returns to Idle. */
    fun cancel() {
        cancelledByUser = true
        val pid = currentProcessId
        if (pid != null) {
            runCatching { YoutubeDL.getInstance().destroyProcessById(pid) }
                .onFailure { Log.w(TAG, "destroyProcessById failed: ${it.tag()}") }
        }
        _state.value = DownloadState.Idle
    }

    /**
     * Trigger an engine update across channels (NIGHTLY -> STABLE -> MASTER).
     * Never runs while a download is active. Returns a status string for UI.
     */
    suspend fun updateEngine(context: Context): String = withContext(Dispatchers.IO) {
        if (isBusy()) {
            return@withContext "Cannot update while a download is running"
        }
        val appContext = context.applicationContext
        if (!NetworkUtil.isOnline(appContext)) {
            return@withContext DownloadError.NoInternet.message
        }
        _isUpdatingEngine.value = true
        try {
            if (!ensureInitialized(appContext)) {
                return@withContext "Engine init failed: ${lastInitError?.message ?: "unknown error"}"
            }
            val result = performUpdateWithFallback(appContext)
            val ver = _engineVersion.value
            when (result) {
                YoutubeDL.UpdateStatus.DONE -> "Engine updated ($ver)"
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Engine up to date ($ver)"
                null -> "Update failed — keeping installed version ($ver)"
            }
        } finally {
            _isUpdatingEngine.value = false
        }
    }

    private suspend fun maybeAutoUpdateEngine(context: Context) {
        if (isBusy() || !NetworkUtil.isOnline(context)) return
        val settings = SettingsRepository(context)
        val lastMs = runCatching { settings.lastEngineUpdateEpochMs.first() }.getOrDefault(0L)
        if (System.currentTimeMillis() - lastMs < ONE_DAY_MS) return

        Log.i(TAG, "Running background daily yt-dlp update check")
        _isUpdatingEngine.value = true
        try {
            performUpdateWithFallback(context)
        } finally {
            _isUpdatingEngine.value = false
        }
    }

    private suspend fun performUpdateWithFallback(context: Context): YoutubeDL.UpdateStatus? =
        updateMutex.withLock {
            val channels = listOf(
                YoutubeDL.UpdateChannel.NIGHTLY,
                YoutubeDL.UpdateChannel.STABLE,
                YoutubeDL.UpdateChannel.MASTER,
            )
            var finalStatus: YoutubeDL.UpdateStatus? = null
            for (channel in channels) {
                try {
                    val status = YoutubeDL.getInstance().updateYoutubeDL(context, channel)
                    if (status != null) {
                        finalStatus = status
                        Log.i(TAG, "updateYoutubeDL($channel) -> $status")
                        break
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "updateYoutubeDL($channel) failed: ${e.tag()}")
                }
            }
            if (finalStatus != null) {
                runCatching { SettingsRepository(context).markEngineUpdateEpochMs() }
                val ver = runCatching { YoutubeDL.getInstance().version(context) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                if (ver != null) _engineVersion.value = ver
            }
            finalStatus
        }

    // ------------------------------------------------------------------ //

    private suspend fun runDownload(context: Context, rawUrl: String, processId: String) {
        var tempDir: File? = null
        try {
            tempDir = File(context.cacheDir, "dl_$processId").apply { mkdirs() }
            val normalizedUrl = LinkValidator.normalizeUrl(rawUrl)

            _state.value = DownloadState.Fetching(normalizedUrl)
            val resolvedUrl = withContext(Dispatchers.IO) {
                FallbackExtractor.resolveRedirects(normalizedUrl)
            }
            if (cancelledByUser) throw InterruptedException("Cancelled")

            // Ensure yt-dlp + FFmpeg finished unpacking before running execute().
            val engineReady = ensureInitialized(context)

            var outputFile: File? = null
            var ytDlFailure: Throwable? = null

            if (engineReady) {
                val (file, err) = tryYtDlpWithRetries(
                    context = context,
                    url = resolvedUrl,
                    backupUrl = normalizedUrl,
                    tempDir = tempDir,
                    processId = processId,
                )
                outputFile = file
                ytDlFailure = err
            } else {
                ytDlFailure = lastInitError
                    ?: YoutubeDLException("Download engine failed to initialize")
            }

            // If yt-dlp failed for a non-fatal reason, try the native Kotlin fallback.
            if (outputFile == null && !cancelledByUser) {
                val mapped = ytDlFailure?.toDownloadError()
                if (mapped != DownloadError.NoInternet &&
                    mapped != DownloadError.StorageFull &&
                    mapped != DownloadError.Cancelled
                ) {
                    Log.i(TAG, "yt-dlp failed (${ytDlFailure?.tag()}), trying FallbackExtractor")
                    _state.value = DownloadState.Downloading(percent = 0, status = "Trying direct resolver…")
                    try {
                        val fallback = FallbackExtractor.download(
                            url = resolvedUrl,
                            tempDir = tempDir,
                            isCancelled = { cancelledByUser },
                            onProgress = { pct, status ->
                                if (!cancelledByUser) {
                                    _state.value = DownloadState.Downloading(percent = pct, status = status)
                                }
                            },
                        )
                        outputFile = fallback.file
                        Log.i(TAG, "FallbackExtractor (${fallback.sourceLabel}) succeeded: ${fallback.file.name}")
                    } catch (fallbackErr: Throwable) {
                        if (fallbackErr is CancellationException || cancelledByUser) {
                            throw InterruptedException("Cancelled")
                        }
                        Log.w(TAG, "FallbackExtractor failed: ${fallbackErr.tag()}")
                        // Prefer specific yt-dlp errors (e.g. PrivateOrLogin / RateLimited),
                        // otherwise surface the fallback/yt-dlp error.
                        if (ytDlFailure == null || mapped == DownloadError.Generic || mapped == DownloadError.EngineInitFailed) {
                            ytDlFailure = fallbackErr
                        }
                    }
                }
            }

            if (cancelledByUser) throw InterruptedException("Cancelled")

            val finalFile = outputFile ?: throw (ytDlFailure ?: IOException("No video output produced"))

            _state.value = DownloadState.Saving()
            val savedName = withContext(Dispatchers.IO) {
                MediaStoreSaver.saveToDownloads(context, finalFile, finalFile.name)
            }
            if (savedName == null) {
                _state.value = DownloadError.Generic.toState("Failed to save file to Downloads folder")
            } else {
                _state.value = DownloadState.Success(
                    displayName = savedName,
                    relativePath = "Download/Download Videos",
                )
            }
        } catch (e: YoutubeDL.CanceledException) {
            Log.i(TAG, "download cancelled by user: $rawUrl")
            _state.value = DownloadState.Idle
        } catch (e: InterruptedException) {
            Log.i(TAG, "download interrupted: $rawUrl")
            _state.value = DownloadState.Idle
        } catch (e: CancellationException) {
            Log.i(TAG, "download coroutine cancelled: $rawUrl")
            _state.value = DownloadState.Idle
        } catch (e: Throwable) {
            if (cancelledByUser) {
                _state.value = DownloadState.Idle
            } else {
                Log.e(TAG, "download failed: ${e.tag()}")
                val errorType = e.toDownloadError()
                if (errorType == DownloadError.Cancelled) {
                    _state.value = DownloadState.Idle
                } else {
                    _state.value = errorType.toState(details = e.conciseDetail())
                }
            }
        } finally {
            currentProcessId = null
            tempDir?.let { dir ->
                runCatching { dir.deleteRecursively() }
                    .onFailure { Log.w(TAG, "temp cleanup failed: ${it.tag()}") }
            }
        }
    }

    private suspend fun tryYtDlpWithRetries(
        context: Context,
        url: String,
        backupUrl: String,
        tempDir: File,
        processId: String,
    ): Pair<File?, Throwable?> {
        // Attempt 1: best quality merged (if FFmpeg ready) or single stream.
        var lastErr: Throwable? = null
        val firstFormat = if (ffmpegReady) FORMAT_MERGED else FORMAT_SINGLE
        val firstRes = runCatching {
            executeYtDlp(url, tempDir, processId, format = firstFormat, mergeMp4 = ffmpegReady)
        }
        firstRes.getOrNull()?.let { return it to null }
        lastErr = firstRes.exceptionOrNull()
        if (cancelledByUser || lastErr is YoutubeDL.CanceledException) {
            throw (lastErr as? YoutubeDL.CanceledException) ?: YoutubeDL.CanceledException()
        }

        // Attempt 2: if merged format failed (e.g. FFmpeg / codec / container mismatch), retry single-stream.
        val errMsg = lastErr?.message?.lowercase().orEmpty()
        val formatOrMergeIssue = ffmpegReady && (
            errMsg.contains("requested format is not available") ||
                errMsg.contains("ffmpeg") ||
                errMsg.contains("merge") ||
                errMsg.contains("postprocess")
            )
        if (formatOrMergeIssue) {
            Log.i(TAG, "Retrying yt-dlp with single-stream format")
            tempDir.listFiles()?.forEach { it.delete() }
            val singleRes = runCatching {
                executeYtDlp(url, tempDir, processId, format = FORMAT_SINGLE, mergeMp4 = false)
            }
            singleRes.getOrNull()?.let { return it to null }
            lastErr = singleRes.exceptionOrNull()
            if (cancelledByUser || lastErr is YoutubeDL.CanceledException) {
                throw (lastErr as? YoutubeDL.CanceledException) ?: YoutubeDL.CanceledException()
            }
        }

        // Attempt 3: if yt-dlp hasn't been updated in the last hour and failed for an extractor reason,
        // self-heal by updating yt-dlp and retrying once.
        val mapped = lastErr?.toDownloadError()
        val canSelfHeal = mapped != DownloadError.NoInternet &&
            mapped != DownloadError.StorageFull &&
            mapped != DownloadError.Cancelled &&
            NetworkUtil.isOnline(context)

        if (canSelfHeal) {
            val settings = SettingsRepository(context)
            val lastUpdateMs = runCatching { settings.lastEngineUpdateEpochMs.first() }.getOrDefault(0L)
            if (System.currentTimeMillis() - lastUpdateMs > ONE_HOUR_MS) {
                _state.value = DownloadState.Downloading(percent = 0, status = "Updating engine & retrying…")
                val status = performUpdateWithFallback(context)
                if (status == YoutubeDL.UpdateStatus.DONE && !cancelledByUser) {
                    val targetUrl = if (url != backupUrl && errMsg.contains("unsupported url")) backupUrl else url
                    tempDir.listFiles()?.forEach { it.delete() }
                    val retryRes = runCatching {
                        executeYtDlp(targetUrl, tempDir, processId, format = firstFormat, mergeMp4 = ffmpegReady)
                    }
                    retryRes.getOrNull()?.let { return it to null }
                    lastErr = retryRes.exceptionOrNull()
                    if (cancelledByUser || lastErr is YoutubeDL.CanceledException) {
                        throw (lastErr as? YoutubeDL.CanceledException) ?: YoutubeDL.CanceledException()
                    }
                }
            }
        }

        return null to lastErr
    }

    private fun executeYtDlp(
        url: String,
        tempDir: File,
        processId: String,
        format: String,
        mergeMp4: Boolean,
    ): File {
        val request = YoutubeDLRequest(url).apply {
            addOption("-f", format)
            if (mergeMp4) {
                addOption("--merge-output-format", "mp4")
            }
            addOption("--no-playlist")
            addOption("--force-ipv4")
            addOption("--socket-timeout", "20")
            addOption("--retries", "3")
            addOption("--fragment-retries", "3")
            addOption("--extractor-retries", "3")
            addOption("--geo-bypass")
            addOption("--concurrent-fragments", "4")
            addOption("--no-mtime")
            addOption("--user-agent", CHROME_UA)
            addOption("-o", "${tempDir.absolutePath}/%(extractor)s_%(id)s.%(ext)s")
        }

        _state.value = DownloadState.Downloading(percent = 0, status = "Starting engine…")

        val response: YoutubeDLResponse = YoutubeDL.getInstance()
            .execute(request, processId) { progress, _, line ->
                if (!cancelledByUser) {
                    val pct = progress.coerceIn(0f, 100f).roundToInt()
                    _state.value = DownloadState.Downloading(
                        percent = pct,
                        status = line.ifBlank { "Downloading…" },
                    )
                }
            }

        if (response.exitCode != 0) {
            throw mapEngineError(response)
        }

        val out = findOutputFile(tempDir)
        if (out == null || out.length() == 0L) {
            throw IOException("yt-dlp produced no output file")
        }
        return out
    }

    /** Pick the largest non-part file in the temp dir. */
    private fun findOutputFile(tempDir: File): File? =
        tempDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part", ignoreCase = true) && !it.name.endsWith(".ytdl", ignoreCase = true) }
            ?.maxByOrNull { it.length() }

    private fun mapEngineError(response: YoutubeDLResponse): Throwable {
        val stderr = response.err?.trim().orEmpty()
        val stdout = response.out?.trim().orEmpty()
        val combined = listOf(stderr, stdout).filter { it.isNotEmpty() }.joinToString("\n")
        return IOException(combined.ifBlank { "yt-dlp exited with code ${response.exitCode}" })
    }
}
