package com.example.videodownloader

import android.app.Application
import android.util.Log
import com.example.videodownloader.data.DownloadRepository
import com.yausername.youtubedl_android.YoutubeDL

/**
 * Application entry point. We initialise the yt-dlp + FFmpeg engines here,
 * once, off the main thread (blueprint: "Call YoutubeDL.getInstance().init
 * and FFmpeg.getInstance().init once, off the main thread").
 *
 * The version string is logged so a developer running Step 4 of the build
 * can confirm the engine is alive: `adb logcat | grep DownloadRepository`.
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
