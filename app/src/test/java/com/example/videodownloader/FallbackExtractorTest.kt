package com.example.videodownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FallbackExtractorTest {

    @Test fun extractTweetId_parses_x_and_twitter_urls() {
        assertEquals("1700000000000000000", FallbackExtractor.extractTweetId("https://x.com/user/status/1700000000000000000?s=20"))
        assertEquals("12345", FallbackExtractor.extractTweetId("https://twitter.com/i/web/status/12345"))
        assertNull(FallbackExtractor.extractTweetId("https://x.com/user"))
    }

    @Test fun parseFxTwitterVideoUrl_picks_highest_bitrate_mp4() {
        val json = """
            {
              "code": 200,
              "tweet": {
                "media": {
                  "videos": [
                    {
                      "url": "https:\/\/video.twimg.com\/fallback.mp4",
                      "variants": [
                        {"content_type": "application/x-mpegURL", "url": "https://video.twimg.com/pl.m3u8"},
                        {"content_type": "video/mp4", "url": "https:\/\/video.twimg.com\/low.mp4", "bitrate": 832000},
                        {"content_type": "video/mp4", "url": "https:\/\/video.twimg.com\/hd.mp4", "bitrate": 2176000}
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        assertEquals("https://video.twimg.com/hd.mp4", FallbackExtractor.parseFxTwitterVideoUrl(json))
    }

    @Test fun parseVxTwitterVideoUrl_reads_media_extended() {
        val json = """
            {
              "media_extended": [
                {"type": "image", "url": "https://pbs.twimg.com/a.jpg"},
                {"type": "video", "url": "https:\/\/video.twimg.com\/clip.mp4"}
              ]
            }
        """.trimIndent()
        assertEquals("https://video.twimg.com/clip.mp4", FallbackExtractor.parseVxTwitterVideoUrl(json))
    }

    @Test fun parseTikWmVideoUrl_prefers_hdplay_and_handles_relative_path() {
        val hdJson = """{"code":0,"data":{"play":"https:\/\/cdn.example.com\/sd.mp4","hdplay":"https:\/\/cdn.example.com\/hd.mp4"}}"""
        assertEquals("https://cdn.example.com/hd.mp4", FallbackExtractor.parseTikWmVideoUrl(hdJson))

        val relJson = """{"code":0,"data":{"play":"/video/media/123.mp4","hdplay":""}}"""
        assertEquals("https://www.tikwm.com/video/media/123.mp4", FallbackExtractor.parseTikWmVideoUrl(relJson))

        val errJson = """{"code":-1,"msg":"error"}"""
        assertNull(FallbackExtractor.parseTikWmVideoUrl(errJson))
    }

    @Test fun parseTikTokHtmlVideoUrl_unescapes_unicode_and_slashes() {
        val html = """<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__">{"playAddr":"https:\/\/v16.tiktokcdn.com\/video\/play\u0026a=1"}</script>"""
        assertEquals("https://v16.tiktokcdn.com/video/play&a=1", FallbackExtractor.parseTikTokHtmlVideoUrl(html))
    }

    @Test fun extractInstagramShortcode_handles_p_reel_reels_tv() {
        assertEquals("reel" to "Cxyz123", FallbackExtractor.extractInstagramShortcode("https://www.instagram.com/reel/Cxyz123/"))
        assertEquals("reel" to "Cxyz123", FallbackExtractor.extractInstagramShortcode("https://www.instagram.com/reels/Cxyz123/"))
        assertEquals("p" to "Cabc", FallbackExtractor.extractInstagramShortcode("https://instagram.com/p/Cabc"))
    }

    @Test fun parseInstagramVideoUrl_extracts_json_and_og_meta() {
        val embedHtml = """{"video_url":"https:\/\/scontent.cdninstagram.com\/v\/clip.mp4?oh=1\u0026oe=2"}"""
        assertEquals(
            "https://scontent.cdninstagram.com/v/clip.mp4?oh=1&oe=2",
            FallbackExtractor.parseInstagramVideoUrl(embedHtml),
        )

        val metaHtml = """<meta property="og:video:secure_url" content="https://scontent.cdninstagram.com/v/meta.mp4?a=1&amp;b=2" />"""
        assertEquals(
            "https://scontent.cdninstagram.com/v/meta.mp4?a=1&b=2",
            FallbackExtractor.parseInstagramVideoUrl(metaHtml),
        )
    }

    @Test fun parseFacebookVideoUrl_prefers_hd_over_sd() {
        val html = """{"playable_url":"https:\/\/video.fbcdn.net\/sd.mp4","browser_native_hd_url":"https:\/\/video.fbcdn.net\/hd.mp4\u0026oh=9"}"""
        assertEquals("https://video.fbcdn.net/hd.mp4&oh=9", FallbackExtractor.parseFacebookVideoUrl(html))
    }
}
