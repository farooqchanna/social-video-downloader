package com.example.videodownloader.data

import android.util.Log
import com.example.videodownloader.data.LinkValidator.Platform
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.CancellationException

/**
 * Native Kotlin HTTP/API fallback engine used when `yt-dlp` cannot extract
 * a public video on Android (for example due to missing `curl_cffi` TLS
 * impersonation on TikTok, or upstream extractor lag on X / Instagram /
 * Facebook).
 *
 * Uses only `HttpURLConnection` and pure-Kotlin string/regex parsing so
 * there are zero extra native dependencies and all parsers can be tested
 * directly in JVM unit tests.
 */
object FallbackExtractor {

    private const val TAG = "FallbackExtractor"
    private const val TIMEOUT_MS = 15_000
    private const val MIN_VIDEO_BYTES = 10_000L

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    data class FallbackResult(
        val file: File,
        val sourceLabel: String,
    )

    /**
     * Resolves short/share redirects (e.g. `fb.watch`, `vm.tiktok.com`,
     * `facebook.com/share/r/...`) to their canonical URL. Returns the
     * original URL if resolution fails or times out.
     */
    fun resolveRedirects(rawUrl: String, maxHops: Int = 6): String {
        var current = LinkValidator.normalizeUrl(rawUrl)
        repeat(maxHops) {
            val conn = runCatching { openConnection(current, method = "GET", followRedirects = false) }
                .getOrNull() ?: return current
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")?.trim()
                    if (location.isNullOrEmpty()) return current
                    val next = URL(URL(current), location).toString()
                    if (next == current) return current
                    current = next
                } else {
                    return current
                }
            } catch (_: Exception) {
                return current
            } finally {
                conn.disconnect()
            }
        }
        return current
    }

    /**
     * Attempts to extract and download a direct video file into [tempDir].
     * Throws an informative [IOException] if all fallback strategies fail.
     */
    fun download(
        url: String,
        tempDir: File,
        isCancelled: () -> Boolean,
        onProgress: (percent: Int, status: String) -> Unit,
    ): FallbackResult {
        if (isCancelled()) throw CancellationException("Cancelled")

        val normalized = LinkValidator.normalizeUrl(url)
        val resolved = resolveRedirects(normalized)
        val platform = LinkValidator.detectPlatform(resolved)
            .takeIf { it != Platform.OTHER }
            ?: LinkValidator.detectPlatform(normalized)

        onProgress(0, "Trying direct resolver…")

        val candidates: List<Pair<String, String>> = when (platform) {
            Platform.TWITTER -> resolveTwitterCandidates(resolved)
            Platform.TIKTOK -> resolveTikTokCandidates(resolved, normalized)
            Platform.INSTAGRAM -> resolveInstagramCandidates(resolved)
            Platform.FACEBOOK -> resolveFacebookCandidates(resolved, normalized)
            Platform.OTHER -> emptyList()
        }

        if (candidates.isEmpty()) {
            throw IOException("No direct video stream found by fallback extractor for $platform")
        }

        var lastError: Throwable? = null
        for ((index, candidate) in candidates.withIndex()) {
            if (isCancelled()) throw CancellationException("Cancelled")
            val (videoUrl, label) = candidate
            val target = File(tempDir, "video_${platform.name.lowercase()}_${index + 1}.mp4")
            try {
                downloadDirectVideo(
                    videoUrl = videoUrl,
                    referer = resolved,
                    target = target,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                )
                return FallbackResult(target, label)
            } catch (e: CancellationException) {
                target.delete()
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Candidate ($label) failed: ${e.message}")
                target.delete()
                lastError = e
            }
        }

        throw lastError ?: IOException("Fallback download failed for $platform")
    }

    // ------------------------------------------------------------------ //
    // Platform resolvers                                                 //
    // ------------------------------------------------------------------ //

    private fun resolveTwitterCandidates(url: String): List<Pair<String, String>> {
        val tweetId = extractTweetId(url) ?: return emptyList()
        val out = mutableListOf<Pair<String, String>>()

        runCatching {
            val json = httpGetText("https://api.fxtwitter.com/i/status/$tweetId")
            parseFxTwitterVideoUrl(json)?.let { out += it to "fxtwitter" }
        }.onFailure { Log.w(TAG, "fxtwitter lookup failed: ${it.message}") }

        runCatching {
            val json = httpGetText("https://api.vxtwitter.com/i/status/$tweetId")
            parseVxTwitterVideoUrl(json)?.let { out += it to "vxtwitter" }
        }.onFailure { Log.w(TAG, "vxtwitter lookup failed: ${it.message}") }

        return out.distinctBy { it.first }
    }

    private fun resolveTikTokCandidates(resolvedUrl: String, originalUrl: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()

        for (candidateUrl in listOf(resolvedUrl, originalUrl).distinct()) {
            runCatching {
                val encoded = URLEncoder.encode(candidateUrl, "UTF-8")
                val json = httpGetText(
                    "https://www.tikwm.com/api/?url=$encoded&hd=1",
                    headers = mapOf("Accept" to "application/json"),
                )
                parseTikWmVideoUrl(json)?.let { out += it to "tikwm" }
            }.onFailure { Log.w(TAG, "tikwm lookup failed: ${it.message}") }
        }

        runCatching {
            val html = httpGetText(
                resolvedUrl,
                headers = mapOf(
                    "User-Agent" to MOBILE_UA,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "en-US,en;q=0.9",
                ),
            )
            parseTikTokHtmlVideoUrl(html)?.let { out += it to "tiktok-html" }
        }.onFailure { Log.w(TAG, "tiktok html lookup failed: ${it.message}") }

        return out.distinctBy { it.first }
    }

    private fun resolveInstagramCandidates(url: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val shortcode = extractInstagramShortcode(url)

        if (shortcode != null) {
            val (kind, code) = shortcode
            runCatching {
                val embedUrl = "https://www.instagram.com/$kind/$code/embed/captioned/"
                val html = httpGetText(
                    embedUrl,
                    headers = mapOf(
                        "User-Agent" to DESKTOP_UA,
                        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                        "Accept-Language" to "en-US,en;q=0.9",
                    ),
                )
                parseInstagramVideoUrl(html)?.let { out += it to "ig-embed" }
            }.onFailure { Log.w(TAG, "ig embed lookup failed: ${it.message}") }
        }

        runCatching {
            val html = httpGetText(
                url,
                headers = mapOf(
                    "User-Agent" to DESKTOP_UA,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "en-US,en;q=0.9",
                ),
            )
            parseInstagramVideoUrl(html)?.let { out += it to "ig-page" }
        }.onFailure { Log.w(TAG, "ig page lookup failed: ${it.message}") }

        return out.distinctBy { it.first }
    }

    private fun resolveFacebookCandidates(resolvedUrl: String, originalUrl: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        for (target in listOf(resolvedUrl, originalUrl).distinct()) {
            runCatching {
                val html = httpGetText(
                    target,
                    headers = mapOf(
                        "User-Agent" to DESKTOP_UA,
                        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                        "Accept-Language" to "en-US,en;q=0.9",
                        "Sec-Fetch-Dest" to "document",
                        "Sec-Fetch-Mode" to "navigate",
                        "Sec-Fetch-Site" to "none",
                    ),
                )
                parseFacebookVideoUrl(html)?.let { out += it to "fb-html" }
            }.onFailure { Log.w(TAG, "fb html lookup failed: ${it.message}") }
        }
        return out.distinctBy { it.first }
    }

    // ------------------------------------------------------------------ //
    // Pure-Kotlin parsers (unit-testable on JVM)                         //
    // ------------------------------------------------------------------ //

    internal fun extractTweetId(url: String): String? =
        Regex("""/status(?:es)?/(\d+)""", RegexOption.IGNORE_CASE)
            .find(url)
            ?.groupValues
            ?.getOrNull(1)

    internal fun parseFxTwitterVideoUrl(json: String): String? {
        val variantsBlock = Regex(""""variants"\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
            .find(json)
            ?.groupValues
            ?.getOrNull(1)

        if (!variantsBlock.isNullOrBlank()) {
            val objRegex = Regex("""\{([^{}]*)}""")
            var bestUrl: String? = null
            var bestBitrate = -1L
            for (match in objRegex.findAll(variantsBlock)) {
                val obj = match.groupValues[1]
                if (!obj.contains("video/mp4", ignoreCase = true)) continue
                val url = extractJsonStringField(obj, "url")?.let(::unescapeMediaUrl) ?: continue
                val bitrate = Regex(""""bitrate"\s*:\s*(\d+)""")
                    .find(obj)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                if (bitrate >= bestBitrate) {
                    bestBitrate = bitrate
                    bestUrl = url
                }
            }
            if (bestUrl != null) return bestUrl
        }

        val videosBlock = Regex(""""videos"\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
            .find(json)
            ?.groupValues
            ?.getOrNull(1) ?: return null
        return extractJsonStringField(videosBlock, "url")?.let(::unescapeMediaUrl)
            ?.takeIf(::isHttpUrl)
    }

    internal fun parseVxTwitterVideoUrl(json: String): String? {
        val mediaExt = Regex(""""media_extended"\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
            .find(json)
            ?.groupValues
            ?.getOrNull(1)

        if (!mediaExt.isNullOrBlank()) {
            val objRegex = Regex("""\{([^{}]*)}""")
            for (match in objRegex.findAll(mediaExt)) {
                val obj = match.groupValues[1]
                val type = extractJsonStringField(obj, "type")?.lowercase()
                if (type == "video" || type == "gif") {
                    val url = extractJsonStringField(obj, "url")?.let(::unescapeMediaUrl)
                    if (url != null && isHttpUrl(url)) return url
                }
            }
        }

        val mediaUrls = Regex(""""mediaURLs"\s*:\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL)
            .find(json)
            ?.groupValues
            ?.getOrNull(1) ?: return null
        return Regex(""""((?:\\.|[^"\\])+)"""")
            .findAll(mediaUrls)
            .map { unescapeMediaUrl(it.groupValues[1]) }
            .firstOrNull { isHttpUrl(it) && it.contains(".mp4", ignoreCase = true) }
    }

    internal fun parseTikWmVideoUrl(json: String): String? {
        val codeOk = Regex(""""code"\s*:\s*0\b""").containsMatchIn(json)
        if (!codeOk) return null

        val raw = extractJsonStringField(json, "hdplay")?.takeIf { it.isNotBlank() }
            ?: extractJsonStringField(json, "play")?.takeIf { it.isNotBlank() }
            ?: return null

        val unescaped = unescapeMediaUrl(raw)
        return when {
            isHttpUrl(unescaped) -> unescaped
            unescaped.startsWith("/") -> "https://www.tikwm.com$unescaped"
            else -> null
        }
    }

    internal fun parseTikTokHtmlVideoUrl(html: String): String? {
        for (key in listOf("playAddr", "downloadAddr")) {
            val value = extractJsonStringField(html, key)?.let(::unescapeMediaUrl)
            if (value != null && isHttpUrl(value)) return value
        }
        return null
    }

    internal fun extractInstagramShortcode(url: String): Pair<String, String>? {
        val match = Regex("""instagram\.com/(p|reel|reels|tv)/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
            .find(url) ?: return null
        val kind = match.groupValues[1].lowercase().let { if (it == "reels") "reel" else it }
        return kind to match.groupValues[2]
    }

    internal fun parseInstagramVideoUrl(html: String): String? {
        for (key in listOf("video_url", "contentUrl")) {
            val found = extractJsonStringField(html, key)?.let(::unescapeMediaUrl)
            if (found != null && isHttpUrl(found)) return found
        }
        return extractMetaOgVideo(html)
    }

    internal fun parseFacebookVideoUrl(html: String): String? {
        val priorityKeys = listOf(
            "browser_native_hd_url",
            "playable_url_quality_hd",
            "hd_src_no_ratelimit",
            "hd_src",
            "browser_native_sd_url",
            "playable_url",
            "sd_src_no_ratelimit",
            "sd_src",
        )
        for (key in priorityKeys) {
            val found = extractJsonStringField(html, key)?.let(::unescapeMediaUrl)
            if (found != null && isHttpUrl(found)) return found
        }
        return extractMetaOgVideo(html)
    }

    internal fun extractMetaOgVideo(html: String): String? {
        val metaRegex = Regex(
            """<meta[^>]+(?:property|name)\s*=\s*["']og:video(?::secure_url)?["'][^>]+content\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        )
        val altOrderRegex = Regex(
            """<meta[^>]+content\s*=\s*["']([^"']+)["'][^>]+(?:property|name)\s*=\s*["']og:video(?::secure_url)?["']""",
            RegexOption.IGNORE_CASE,
        )
        val raw = metaRegex.find(html)?.groupValues?.getOrNull(1)
            ?: altOrderRegex.find(html)?.groupValues?.getOrNull(1)
            ?: return null
        return unescapeMediaUrl(raw).takeIf(::isHttpUrl)
    }

    internal fun extractJsonStringField(text: String, fieldName: String): String? {
        val pattern = Regex(""""${Regex.escape(fieldName)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
        return pattern.find(text)?.groupValues?.getOrNull(1)
    }

    internal fun unescapeMediaUrl(raw: String): String {
        var s = raw.trim()
            .replace("""\/""", "/")
            .replace("&amp;", "&")
        s = Regex("""\\u([0-9a-fA-F]{4})""").replace(s) { match ->
            match.groupValues[1].toInt(16).toChar().toString()
        }
        return s
    }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) ||
            url.startsWith("http://", ignoreCase = true)

    // ------------------------------------------------------------------ //
    // HTTP client & streaming download                                   //
    // ------------------------------------------------------------------ //

    private fun openConnection(
        url: String,
        method: String = "GET",
        followRedirects: Boolean = true,
        headers: Map<String, String> = emptyMap(),
    ): HttpURLConnection {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = followRedirects
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("User-Agent", DESKTOP_UA)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return conn
    }

    private fun httpGetText(url: String, headers: Map<String, String> = emptyMap()): String {
        val conn = openConnection(url, headers = headers)
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code == 429) throw IOException("HTTP Error 429: Too Many Requests")
            if (code !in 200..299) {
                throw IOException("HTTP Error $code from ${URL(url).host}")
            }
            return body
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadDirectVideo(
        videoUrl: String,
        referer: String,
        target: File,
        isCancelled: () -> Boolean,
        onProgress: (percent: Int, status: String) -> Unit,
    ) {
        val conn = openConnection(
            videoUrl,
            headers = mapOf(
                "Referer" to referer,
                "Accept" to "*/*",
            ),
        )
        try {
            val code = conn.responseCode
            if (code == 429) throw IOException("HTTP Error 429: Too Many Requests")
            if (code !in 200..299) throw IOException("HTTP Error $code downloading video stream")

            val contentType = conn.contentType?.lowercase().orEmpty()
            if (contentType.contains("text/html")) {
                throw IOException("Server returned HTML page instead of video stream")
            }

            val totalBytes = conn.contentLengthLong
            var downloaded = 0L
            var lastReportedPct = -1
            val buffer = ByteArray(16 * 1024)

            conn.inputStream.use { input ->
                target.outputStream().use { output ->
                    while (true) {
                        if (isCancelled()) throw CancellationException("Cancelled")
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read

                        if (totalBytes > 0) {
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            if (pct != lastReportedPct) {
                                lastReportedPct = pct
                                val mb = downloaded / (1024f * 1024f)
                                val totalMb = totalBytes / (1024f * 1024f)
                                onProgress(pct, String.format("%.1f MB / %.1f MB", mb, totalMb))
                            }
                        } else if (lastReportedPct < 0) {
                            lastReportedPct = 0
                            onProgress(0, "Downloading video stream…")
                        }
                    }
                    output.flush()
                }
            }

            if (target.length() < MIN_VIDEO_BYTES) {
                throw IOException("Downloaded file is too small (${target.length()} bytes)")
            }
            onProgress(100, "Download complete")
        } finally {
            conn.disconnect()
        }
    }
}
