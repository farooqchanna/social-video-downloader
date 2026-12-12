package com.example.videodownloader.model

/**
 * Single source of truth for what the UI shows. The states follow the
 * blueprint exactly:
 *
 *     Idle → Fetching → Downloading → Saving → Success or Error
 *     Cancel returns to Idle
 *
 * The progress percentage and the human-readable status line live inside
 * [Downloading] / [Saving] so the UI can render them without mapping.
 */
sealed interface DownloadState {

    /** Nothing happening. The Paste / Download buttons are enabled. */
    data object Idle : DownloadState

    /**
     * yt-dlp is fetching metadata (extractor selection, format probing)
     * before the first byte is downloaded. No progress percentage yet.
     */
    data class Fetching(val url: String) : DownloadState

    /** Bytes are coming down. [percent] is 0..100 (clamped). */
    data class Downloading(
        val percent: Int,
        val status: String,
    ) : DownloadState

    /** Download finished, file is being moved into MediaStore. */
    data class Saving(val percent: Int = 100, val status: String = "Saving…") : DownloadState

    /** Final file path inside the user-visible Downloads tree. */
    data class Success(val displayName: String, val relativePath: String) : DownloadState

    /** A user-facing error, already mapped by [DownloadError.toState], with optional technical details. */
    data class Error(
        val message: String,
        val details: String? = null,
    ) : DownloadState
}

/** True for any state where a download is in flight (Fetching / Downloading / Saving). */
val DownloadState.isBusy: Boolean
    get() = this is DownloadState.Fetching ||
        this is DownloadState.Downloading ||
        this is DownloadState.Saving
