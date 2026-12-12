package com.example.videodownloader.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class DownloadErrorTest {

    @Test fun maps_engine_init_errors() {
        assertEquals(
            DownloadError.EngineInitFailed,
            IOException("The library has not been initialized").toDownloadError(),
        )
        assertEquals(
            DownloadError.EngineInitFailed,
            IOException("Cannot run program \"/data/user/0/app/python\": error=13, Permission denied").toDownloadError(),
        )
    }

    @Test fun maps_rate_limit_errors() {
        assertEquals(
            DownloadError.RateLimited,
            IOException("ERROR: [TikTok] 123: HTTP Error 429: Too Many Requests").toDownloadError(),
        )
    }

    @Test fun maps_network_and_timeout_errors() {
        assertEquals(
            DownloadError.NoInternet,
            IOException("Unable to resolve host \"api.fxtwitter.com\"").toDownloadError(),
        )
        assertEquals(
            DownloadError.NoInternet,
            IOException("SocketTimeoutException: failed to connect").toDownloadError(),
        )
    }

    @Test fun maps_login_and_private_errors() {
        assertEquals(
            DownloadError.PrivateOrLogin,
            IOException("ERROR: [Instagram] login required to view this video").toDownloadError(),
        )
    }

    @Test fun maps_no_video_errors() {
        assertEquals(
            DownloadError.NoVideo,
            IOException("ERROR: No video formats found!").toDownloadError(),
        )
    }

    @Test fun maps_storage_errors() {
        assertEquals(
            DownloadError.StorageFull,
            IOException("write failed: ENOSPC (No space left on device)").toDownloadError(),
        )
    }

    @Test fun maps_cancellation() {
        assertEquals(DownloadError.Cancelled, InterruptedException("Cancelled").toDownloadError())
    }

    @Test fun conciseDetail_picks_yt_dlp_error_line() {
        val ex = IOException("[debug] info\nWARNING: skipping\nERROR: [TikTok] status code 0")
        val detail = ex.conciseDetail()!!
        assertTrue(detail.startsWith("ERROR:"))
        assertTrue(detail.contains("status code 0"))
    }
}
