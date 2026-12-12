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
    RateLimited("Too many requests — please wait a moment and try again"),
    StorageFull("Not enough storage space"),
    EngineInitFailed("Download engine failed to start — tap Update engine or restart"),
    Cancelled("Download cancelled"),
    Generic("Download failed. Try updating the engine or check the link"),
    ;

    fun toState(details: String? = null): DownloadState.Error =
        DownloadState.Error(message = message, details = details)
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
        // cancelled — short-circuit so the UI returns to Idle, not Error.
        this is InterruptedException ||
            text.contains("interrupted") ||
            text.contains("canceled") ||
            text.contains("cancelled") -> DownloadError.Cancelled

        // engine init / binary execution failure
        text.contains("not initialized") ||
            text.contains("not been initialized") ||
            text.contains("cannot run program") ||
            text.contains("permission denied") ||
            text.contains("no such file or directory") ||
            text.contains("cannot link executable") -> DownloadError.EngineInitFailed

        // rate limiting
        text.contains("http error 429") ||
            text.contains("too many requests") ||
            text.contains("rate limit") -> DownloadError.RateLimited

        // network / DNS / timeouts
        text.contains("no connection") ||
            text.contains("unable to resolve") ||
            text.contains("unknownhost") ||
            text.contains("connection refused") ||
            text.contains("connection reset") ||
            text.contains("connection timed out") ||
            text.contains("timed out") ||
            text.contains("sockettimeout") ||
            text.contains("network is unreachable") ||
            text.contains("errno -2") ||
            text.contains("errno 110") ||
            text.contains("failed to connect") -> DownloadError.NoInternet

        // login wall / private
        text.contains("login required") ||
            text.contains("log in") ||
            text.contains("private video") ||
            text.contains("sign in") ||
            text.contains("cookies") && text.contains("required") ||
            text.contains("requested content is not available") && text.contains("rate-limit") -> DownloadError.PrivateOrLogin

        // no usable video format
        text.contains("no video formats") ||
            text.contains("requested format is not available") ||
            text.contains("no video") ||
            text.contains("unsupported url") ||
            text.contains("does not contain a video") -> DownloadError.NoVideo

        // storage
        text.contains("nospace") ||
            text.contains("no space left") ||
            text.contains("disk full") ||
            text.contains("enospc") -> DownloadError.StorageFull

        else -> DownloadError.Generic
    }
}

/**
 * Extracts a concise, human-readable technical summary from an engine
 * error message (picking the `ERROR:` line when yt-dlp emits verbose logs).
 */
fun Throwable.conciseDetail(): String? {
    val raw = message?.trim().orEmpty()
    if (raw.isEmpty()) return this::class.java.simpleName
    val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val errorLine = lines.lastOrNull { it.startsWith("ERROR:", ignoreCase = true) }
    val picked = errorLine ?: lines.lastOrNull() ?: raw
    return picked.take(280)
}

/** Convenience so the repository can log the technical cause next to the friendly message. */
fun Throwable.tag(): String =
    "${this::class.java.simpleName}: ${message ?: "(no message)"}"
