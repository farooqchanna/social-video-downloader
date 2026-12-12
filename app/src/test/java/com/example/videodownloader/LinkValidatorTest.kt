package com.example.videodownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for [LinkValidator]. These run as part of
 * `:app:testDebugUnitTest` and cover blueprint Step 3's "done when":
 *
 *   "All four platforms pass, look-alikes like notx.com fail"
 *
 * plus the short-link requirement from the final checklist (fb.watch,
 * vm.tiktok.com) and the substring-rejection rule from section 4
 * ("match on the parsed host, not on a substring of the whole URL").
 */
class LinkValidatorTest {

    // ------------------------------------------------------------------ //
    // Supported: every variant of every platform from section 4.         //
    // ------------------------------------------------------------------ //

    @Test fun facebook_plain() = assertSupported("https://facebook.com/watch?v=123")
    @Test fun facebook_www() = assertSupported("https://www.facebook.com/someuser/posts/456")
    @Test fun facebook_m() = assertSupported("https://m.facebook.com/story.php?id=1")
    @Test fun facebook_fb_watch() = assertSupported("https://fb.watch/abc123/")
    @Test fun facebook_schemeless() = assertSupported("facebook.com/watch?v=123")

    @Test fun twitter_plain() = assertSupported("https://twitter.com/user/status/1700000000000000000")
    @Test fun twitter_www() = assertSupported("https://www.twitter.com/i/web/status/123")
    @Test fun x_plain() = assertSupported("https://x.com/user/status/123")
    @Test fun x_www() = assertSupported("https://www.x.com/user/status/456")
    @Test fun x_schemeless() = assertSupported("x.com/user/status/123")

    @Test fun instagram_plain() = assertSupported("https://instagram.com/p/Cabc123/")
    @Test fun instagram_www() = assertSupported("https://www.instagram.com/reel/Cxyz/")
    @Test fun instagram_schemeless() = assertSupported("instagram.com/p/Cabc123/")

    @Test fun tiktok_plain() = assertSupported("https://tiktok.com/@user/video/123")
    @Test fun tiktok_www() = assertSupported("https://www.tiktok.com/@user/video/456")
    @Test fun tiktok_vm() = assertSupported("https://vm.tiktok.com/Z123abc/")
    @Test fun tiktok_vt() = assertSupported("https://vt.tiktok.com/Z123abc/")
    @Test fun tiktok_schemeless_vm() = assertSupported("vm.tiktok.com/Z123abc/")

    @Test fun mixed_case_is_supported() {
        // The regex is case-insensitive; capitals must not break detection.
        assertSupported("HTTPS://WWW.FACEBOOK.COM/watch?v=1")
        assertSupported("https://WWW.Instagram.com/p/Cabc/")
        assertSupported("https://WWW.Twitter.COM/user/status/1")
    }

    // ------------------------------------------------------------------ //
    // Look-alikes and unsupported sites (blueprint section 4 + Step 3).  //
    // ------------------------------------------------------------------ //

    @Test fun notx_com_without_scheme_is_not_supported() {
        // Blueprint's canonical look-alike. Bare-host regex must not match.
        assertNull(LinkValidator.extractUrl("notx.com"))
        assertFalse(LinkValidator.isSupportedUrl("notx.com"))
    }

    @Test fun notx_com_with_scheme_is_not_supported() {
        // Scheme-bearing version: extractUrl finds the URL, but isSupportedUrl
        // rejects the host because "notx.com" is neither "x.com" nor a
        // subdomain of it.
        val url = "https://notx.com/foo"
        assertEquals(url, LinkValidator.extractUrl(url))
        assertFalse(LinkValidator.isSupportedUrl(url))
    }

    @Test fun facebook_dot_com_dot_evil_tld_is_not_a_substring_match() {
        // Anti-substring-match test: the host of this URL is
        // "facebook.com.evil.tld", NOT "facebook.com". Both the bare-host
        // regex (no scheme) and the host parser (with scheme) must reject it.
        val schemeless = "facebook.com.evil.tld/foo"
        assertNull(LinkValidator.extractUrl(schemeless))

        val withScheme = "https://facebook.com.evil.tld/foo"
        assertEquals(withScheme, LinkValidator.extractUrl(withScheme))
        assertFalse(LinkValidator.isSupportedUrl(withScheme))
    }

    @Test fun youtube_is_out_of_scope() {
        assertFalse(LinkValidator.isSupportedUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
    }

    @Test fun vimeo_is_out_of_scope() {
        assertFalse(LinkValidator.isSupportedUrl("https://vimeo.com/22439234"))
    }

    @Test fun example_com_is_unsupported() {
        assertFalse(LinkValidator.isSupportedUrl("https://example.com/foo"))
    }

    @Test fun empty_and_blank_inputs() {
        assertNull(LinkValidator.extractUrl(""))
        assertNull(LinkValidator.extractUrl("   "))
        assertNull(LinkValidator.extractUrl(null))
        assertFalse(LinkValidator.isSupportedUrl(""))
        assertFalse(LinkValidator.isSupportedUrl(null))
    }

    @Test fun non_url_text_returns_null() {
        assertNull(LinkValidator.extractUrl("see section 5.2 of the spec"))
        assertNull(LinkValidator.extractUrl("hello world"))
    }

    // ------------------------------------------------------------------ //
    // Extract the first URL out of caption text (blueprint F1).          //
    // ------------------------------------------------------------------ //

    @Test fun extract_first_url_from_caption_with_https_link() {
        val text = "Check out this video! https://x.com/user/status/123 you'll love it"
        assertEquals("https://x.com/user/status/123", LinkValidator.extractUrl(text))
    }

    @Test fun extract_first_url_from_caption_with_bare_host() {
        val text = "Look at vm.tiktok.com/Zabc/ — sent from my phone"
        assertEquals("vm.tiktok.com/Zabc/", LinkValidator.extractUrl(text))
    }

    @Test fun extract_strips_trailing_punctuation() {
        // Pasted text often ends a URL with a period or comma that is not
        // part of the URL; extractUrl trims those.
        assertEquals(
            "https://www.instagram.com/p/Cabc",
            LinkValidator.extractUrl("see https://www.instagram.com/p/Cabc."),
        )
        assertEquals(
            "https://www.tiktok.com/@u/video/1",
            LinkValidator.extractUrl("(https://www.tiktok.com/@u/video/1)"),
        )
    }

    @Test fun extract_picks_first_when_multiple_urls_present() {
        val text = "first https://facebook.com/1 then https://x.com/2"
        assertEquals("https://facebook.com/1", LinkValidator.extractUrl(text))
    }

    // ------------------------------------------------------------------ //
    // parseHost: scheme / userinfo / port / path stripping.              //
    // ------------------------------------------------------------------ //

    @Test fun parseHost_strips_scheme_path_and_query() {
        assertEquals("www.x.com", LinkValidator.parseHost("https://www.x.com/user/status/1?ref=a"))
        assertEquals("vm.tiktok.com", LinkValidator.parseHost("vm.tiktok.com/Zabc/"))
        assertEquals("fb.watch", LinkValidator.parseHost("https://fb.watch/xyz"))
    }

    @Test fun parseHost_strips_port() {
        assertEquals("x.com", LinkValidator.parseHost("https://x.com:443/status/1"))
    }

    @Test fun parseHost_strips_userinfo() {
        assertEquals("x.com", LinkValidator.parseHost("https://user:pw@x.com/status/1"))
    }

    @Test fun parseHost_lowercases() {
        assertEquals("www.facebook.com", LinkValidator.parseHost("HTTPS://WWW.Facebook.COM/Watch"))
    }

    @Test fun firstSupportedUrl_returns_null_for_unsupported() {
        assertNull(LinkValidator.firstSupportedUrl("https://youtube.com/watch?v=1"))
    }

    @Test fun firstSupportedUrl_returns_url_for_supported_inside_caption() {
        assertEquals(
            "https://www.tiktok.com/@u/video/1",
            LinkValidator.firstSupportedUrl("wow https://www.tiktok.com/@u/video/1 cool"),
        )
    }

    @Test fun normalizeUrl_prepends_https_when_missing() {
        assertEquals("https://vm.tiktok.com/Z123/", LinkValidator.normalizeUrl("vm.tiktok.com/Z123/"))
        assertEquals("https://x.com/u/status/1", LinkValidator.normalizeUrl("  https://x.com/u/status/1 "))
        assertEquals("http://fb.watch/abc", LinkValidator.normalizeUrl("http://fb.watch/abc"))
    }

    @Test fun detectPlatform_maps_all_supported_hosts() {
        assertEquals(LinkValidator.Platform.FACEBOOK, LinkValidator.detectPlatform("https://fb.watch/abc"))
        assertEquals(LinkValidator.Platform.FACEBOOK, LinkValidator.detectPlatform("https://m.facebook.com/reel/1"))
        assertEquals(LinkValidator.Platform.TWITTER, LinkValidator.detectPlatform("https://x.com/u/status/1"))
        assertEquals(LinkValidator.Platform.TWITTER, LinkValidator.detectPlatform("https://twitter.com/u/status/1"))
        assertEquals(LinkValidator.Platform.INSTAGRAM, LinkValidator.detectPlatform("https://www.instagram.com/reel/Cxyz/"))
        assertEquals(LinkValidator.Platform.TIKTOK, LinkValidator.detectPlatform("https://vt.tiktok.com/Z123/"))
        assertEquals(LinkValidator.Platform.OTHER, LinkValidator.detectPlatform("https://example.com/v"))
    }

    // ------------------------------------------------------------------ //
    // Helpers                                                             //
    // ------------------------------------------------------------------ //

    private fun assertSupported(url: String) {
        assertTrue("expected supported: $url", LinkValidator.isSupportedUrl(url))
        assertNotNull("expected to extract a URL from: $url", LinkValidator.extractUrl(url))
    }
}
