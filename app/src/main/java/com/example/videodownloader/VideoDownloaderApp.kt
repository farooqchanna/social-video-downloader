package com.example.videodownloader

import android.app.Application
import android.util.Log
import com.example.videodownloader.data.DownloadRepository

/**
 * Application entry point. We initialise the yt-dlp + FFmpeg engines here,
 * once, off the main thread; [DownloadRepository.ensureInitialized] ensures any
 * download or update awaits completion cleanly.
 */
class VideoDownloaderApp : Application() {

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Application onCreate — initialising engines")
        DownloadRepository.initEngine(this)
    }

    companion object {
        private const val TAG = "VideoDownloaderApp"

        /** Visible to other components for diagnostics only. */
        @Suppress("unused")
        const val YT_DLP_PACKAGE_NOTE =
            "engine: junkfood02/youtubedl-android 0.18.x, package com.yausername.youtubedl_android"
    }
}
