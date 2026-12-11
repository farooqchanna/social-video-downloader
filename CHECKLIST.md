# Final test checklist (blueprint section 10)

Run these on a real device before publishing the APK. The "where to look"
column points at the file that implements each behavior, so a failure can be
traced without re-reading the whole tree.

- [ ] A public video downloads from each of the four platforms
      — `data/DownloadRepository.kt` (`runDownload`), supported-host list in
      `data/LinkValidator.kt`.
- [ ] Short links (`fb.watch`, `vm.tiktok.com`) work
      — `data/LinkValidator.kt` (`SUPPORTED_SUFFIXES` + subdomain matcher);
      covered by `LinkValidatorTest`.
- [ ] Downloaded videos play with sound
      — `data/DownloadRepository.kt` uses `-f "bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b"`
      with `--merge-output-format mp4`, so audio and video are muxed into one
      `.mp4`; `data/MediaStoreSaver.kt` writes it with MIME `video/mp4`.
- [ ] Reopening the app does not re-download the same link
      — `data/SettingsRepository.kt` persists `last_handled_link`;
      `ui/DownloadViewModel.kt#onClipboardLink` short-circuits on a match.
- [ ] Cancel leaves no partial file
      — `data/DownloadRepository.kt#runDownload` `finally` block calls
      `tempDir.deleteRecursively()`; `YoutubeDL.destroyProcessById` stops the
      engine and `CanceledException` is caught separately.
- [ ] Rotating the screen does not restart the download
      — `AndroidManifest.xml` sets `configChanges="orientation|screenSize|..."`
      on `MainActivity`, so the Activity is not recreated; the
      `DownloadRepository` singleton StateFlow survives.
- [ ] Airplane mode shows an error, not a crash
      — `ui/DownloadViewModel.kt#downloadVideo` pre-checks
      `NetworkUtil.isOnline`; if the user toggles airplane mid-download,
      `YoutubeDLException` is caught in `runDownload` and mapped to
      `DownloadError.NoInternet` via `model/DownloadError.kt#toDownloadError`.
- [ ] Tested on Android 9 or lower and on Android 13 or higher
      — minSdk 26 (Android 8); storage paths branch on `Build.VERSION.SDK_INT`
      in `data/MediaStoreSaver.kt`; permissions branch in
      `MainActivity.kt#requestRequiredPermissions`.

## Error message coverage (blueprint section 8)

Every row of section 8 has a code path that produces it.

| Case | Message | Where it is produced |
|---|---|---|
| Empty or invalid link | Enter a valid video link | `DownloadViewModel.downloadVideo` sets `_localError` from `DownloadError.InvalidLink` |
| Other website | Only Facebook, X, Instagram and TikTok links work | Same path, `DownloadError.UnsupportedSite` |
| No internet | No internet connection | `DownloadViewModel` pre-check + `toDownloadError` mapping in `DownloadRepository.runDownload` |
| Private or login needed | This video is private or needs a login | `model/DownloadError.kt#toDownloadError` matches `login required` / `private video` in stderr |
| No video in post | No video found at this link | `toDownloadError` matches `no video formats` / `requested format is not available` |
| Storage full | Not enough storage space | `toDownloadError` matches `nospace` / `no space left` / `enospc` |
| Anything else | Download failed. Update the engine and try again | `DownloadError.Generic`, the catch-all |
| Cancelled | (returns to Idle — no message) | `YoutubeDL.CanceledException` caught in `runDownload` |

In every error case the technical cause is logged to Logcat via
`Throwable.tag()` so a developer can `adb logcat | grep DownloadRepository`
without the user seeing the raw stderr.

## Distribution

The app ships GPL-3.0 code (the youtubedl-android library). If you publish
the APK you must also publish the source. Plan to share the APK directly —
Google Play is likely to reject downloaders for these platforms.

Users should only save their own videos or ones they have permission to
save; the platforms' terms generally restrict downloading.
