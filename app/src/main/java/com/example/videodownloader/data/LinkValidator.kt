package com.example.videodownloader.data

import java.util.Locale

/**
 * Pure-Kotlin link extraction + validation. No Android dependencies on
 * purpose, so [LinkValidatorTest] can run as a plain JVM unit test.
 *
 * Blueprint section 4: match on the parsed **host**, not on a substring of
 * the whole URL. Accept subdomains (`www.`, `m.`, `vm.`, `vt.`).
 *
 * Supported:
 *   Facebook   facebook.com, fb.watch
 *   Twitter/X  twitter.com, x.com
 *   Instagram  instagram.com
 *   TikTok     tiktok.com
 *
 * Look-alikes such as `notx.com` must FAIL: the host has to end with
 * `<suffix>` or be exactly `<suffix>`, never just contain it.
 */
object LinkValidator {

    enum class Platform {
        FACEBOOK,
        TWITTER,
        INSTAGRAM,
        TIKTOK,
        OTHER,
    }

    private val SUPPORTED_SUFFIXES = listOf(
        "facebook.com",
        "fb.watch",
        "twitter.com",
        "x.com",
        "instagram.com",
        "tiktok.com",
    )

    /** Matches an explicit `http(s)://…` URL anywhere in free text. */
    private val HTTP_URL_REGEX =
        Regex("""(?i)\bhttps?://[^\s<>"']+""")

    /**
     * Matches a bare-host link to one of the known platforms, with an
     * optional path. The subdomain group is `*` (zero or more) so
     * `facebook.com/…` and `vm.tiktok.com/…` both match.
     *
     * The negative lookahead `(?![a-zA-Z0-9.-])` after the suffix is the
     * key defence against substring matches: it forces the suffix to end
     * at a real URL boundary (slash, colon, whitespace, end-of-input).
     * Without it, `facebook.com.evil.tld/foo` would match `facebook.com`
     * as a substring — exactly the failure blueprint section 4 warns about.
     */
    private val BARE_HOST_REGEX = Regex(
        """(?i)\b(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)*""" +
            """(?:facebook\.com|fb\.watch|twitter\.com|x\.com|instagram\.com|tiktok\.com)""" +
            """(?![a-zA-Z0-9.-])""" +
            """(?:/[^\s<>"']*)?"""
    )

    /**
     * Pull the first URL-looking token out of arbitrary pasted/clipboard
     * text. Shared text often includes a caption around the link; we only
     * care about the link itself.
     *
     * Returns the raw matched string (may or may not have a scheme) or
     * `null` if nothing URL-shaped is present.
     */
    fun extractUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val httpMatch = HTTP_URL_REGEX.find(text)
        val bareMatch = BARE_HOST_REGEX.find(text)
        return listOfNotNull(httpMatch, bareMatch)
            .minByOrNull { it.range.first }
            ?.value
            ?.trimEnd('.', ',', ';', ':', ')', ']')
    }

    /** Returns the lowercased registrable host, or `null` if not parseable. */
    fun parseHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        var s = url.trim()

        // Strip scheme.
        val schemeIdx = s.indexOf("://")
        if (schemeIdx >= 0) s = s.substring(schemeIdx + 3)

        // Cut at the first path / query / fragment marker.
        val endIdx = s.indexOfFirst { it == '/' || it == '?' || it == '#' }
        if (endIdx >= 0) s = s.substring(0, endIdx)

        // Strip userinfo if present ("user:pass@host").
        val atIdx = s.lastIndexOf('@')
        if (atIdx >= 0) s = s.substring(atIdx + 1)

        // Strip port.
        val colonIdx = s.indexOf(':')
        if (colonIdx >= 0) s = s.substring(0, colonIdx)

        if (s.isBlank()) return null
        return s.lowercase(Locale.ROOT)
    }

    /**
     * True if [url] points to one of the supported platforms. The host is
     * compared against each suffix with the rule "host equals suffix OR
     * host ends with `.suffix`" — a strict boundary that rejects
     * `notx.com`, `facebook.com.evil.tld`, etc.
     */
    fun isSupportedUrl(url: String?): Boolean {
        val host = parseHost(url) ?: return false
        return SUPPORTED_SUFFIXES.any { suffix -> hostMatches(host, suffix) }
    }

    /**
     * Convenience for the UI / ViewModel: returns the first supported URL
     * found in the text, or `null` if none. The caller decides whether the
     * null result means "empty/invalid" vs "unsupported site" by also
     * checking [extractUrl].
     */
    fun firstSupportedUrl(text: String?): String? {
        val raw = extractUrl(text) ?: return null
        return if (isSupportedUrl(raw)) raw else null
    }

    /** Ensures bare links like `vm.tiktok.com/abc` get an `https://` scheme. */
    fun normalizeUrl(url: String): String {
        val trimmed = url.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    fun detectPlatform(url: String?): Platform {
        val host = parseHost(url) ?: return Platform.OTHER
        return when {
            hostMatches(host, "facebook.com") || hostMatches(host, "fb.watch") -> Platform.FACEBOOK
            hostMatches(host, "twitter.com") || hostMatches(host, "x.com") -> Platform.TWITTER
            hostMatches(host, "instagram.com") -> Platform.INSTAGRAM
            hostMatches(host, "tiktok.com") -> Platform.TIKTOK
            else -> Platform.OTHER
        }
    }

    private fun hostMatches(host: String, suffix: String): Boolean {
        val h = host.trimEnd('.')
        val s = suffix.lowercase(Locale.ROOT)
        return h == s || h.endsWith(".$s")
    }
}
