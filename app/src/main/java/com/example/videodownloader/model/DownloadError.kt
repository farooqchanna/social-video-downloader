package com.example.videodownloader.model

/**
 * Every error case from blueprint section 8, plus the catch-all. Each case
 * carries the *exact* user-facing message string from the table; the
 * repository maps engine errors and `IOException`s into one of these.
 *
 * The technical cause is logged separately to Logcat — the user only ever
 * sees [message].
 */
enum class DownloadError(val message: String) {
    InvalidLink("Enter a valid video link"),
    UnsupportedSite("Only Facebook, X, Instagram and TikTok links work"),
    NoInternet("No internet connection"),
    PrivateOrLogin("This video is private or needs a login"),
    NoVideo("No video found at this link"),
    StorageFull("Not enough storage space"),
    Cancelled("Download cancelled"),
    Generic("Download failed. Update the engine and try again"),
    ;

    fun toState(): DownloadState.Error = DownloadState.Error(message)
}

/**
 * Best-effort mapping of an arbitrary throwable to a [DownloadError].
 *
 * yt-dlp's stderr (surfaced by the library as `YoutubeDL.Response.err` or
 * `YoutubeDL.Exception.getMessage()`) contains recognizable substrings for
 * the common failure modes. We match those; everything else falls through
 * to [DownloadError.Generic].
 */
fun Throwable.toDownloadError(): DownloadError {
    val text = (message ?: "").lowercase()
    return when {
        // network / DNS
        text.contains("no connection") ||
            text.contains("unable to resolve") ||
            text.contains("connection refused") ||
            text.contains("connection timed out") ||
            text.contains("network is unreachable") ||
            text.contains("errno -2") ||
            text.contains("errno 110") -> DownloadError.NoInternet

        // login wall / private
        text.contains("login required") ||
            text.contains("log in") ||
            text.contains("private video") ||
            text.contains("login") && text.contains("required") -> DownloadError.PrivateOrLogin

        // no usable video format
        text.contains("no video formats") ||
            text.contains("requested format is not available") ||
            text.contains("no video") -> DownloadError.NoVideo

        // storage
        text.contains("nospace") ||
            text.contains("no space left") ||
            text.contains("disk full") ||
            text.contains("enospc") -> DownloadError.StorageFull

        // cancelled — short-circuit so the UI returns to Idle, not Error.
        this is InterruptedException ||
            text.contains("interrupted") ||
            text.contains("cancel") -> DownloadError.Cancelled

        else -> DownloadError.Generic
    }
}

/** Convenience so the repository can log the technical cause next to the friendly message. */
fun Throwable.tag(): String =
    "${this::class.java.simpleName}: ${message ?: "(no message)"}"
