# Video Downloader (Android)

A small Android app that downloads **public** videos from Facebook, Twitter/X, Instagram and TikTok, from a pasted link or a link detected in the clipboard.

> ⚠️ This project uses **GPL-3.0** code (the `youtubedl-android` library). If you distribute the app you must release the source under compatible terms. The platforms' terms generally restrict downloading; only save videos you own or have permission to save. Some Facebook / Instagram links may fail because the site demands a login — this is an expected limit of version 1.

## Tech stack

| Item | Choice |
|---|---|
| Language | Kotlin |
| UI | Jetpack Compose, Material 3 |
| Architecture | Single activity, MVVM, StateFlow |
| Min SDK | 26 (Android 8.0) |
| Compile / target SDK | 36 |
| Download engine | `io.github.junkfood02.youtubedl-android:library:0.18.1` + `:ffmpeg:0.18.1` (runs yt-dlp on the phone) |
| Background work | Foreground service (type `dataSync`) |
| Settings storage | DataStore Preferences |
| Package name | `com.example.videodownloader` (rename before release) |

## What it does (by build step)

The blueprint defines ten build steps. They are all implemented in this source tree:

| Step | What was built | Where |
|---|---|---|
| 1 | Project skeleton, dependencies, manifest | `settings.gradle.kts`, `app/build.gradle.kts`, `AndroidManifest.xml` |
| 2 | UI + ViewModel with the state machine from section 5 | `ui/DownloadScreen.kt`, `ui/DownloadViewModel.kt`, `model/DownloadState.kt` |
| 3 | Link extraction + validation, with unit tests | `data/LinkValidator.kt`, `LinkValidatorTest.kt` |
| 4 | Engine init + update (yt-dlp version → Logcat) | `VideoDownloaderApp.kt`, `data/DownloadRepository.kt#updateEngine` |
| 5 | Download to cache with progress + cancel | `data/DownloadRepository.kt#download` |
| 6 | Save to `Download/Download Videos` (MediaStore on 10+, Downloads + MediaScanner on 8–9) | `data/MediaStoreSaver.kt` |
| 7 | Foreground service + progress notification | `service/DownloadService.kt` |
| 8 | Clipboard detection + Auto-download switch | `MainActivity.kt#onWindowFocusChanged`, `data/SettingsRepository.kt` |
| 9 | Error mapping for every case in section 8 | `model/DownloadError.kt`, `data/DownloadRepository.kt` |
| 10 | Launcher icon, final checklist | `res/mipmap-anydpi-v26/`, `res/drawable/`, `CHECKLIST.md` |

## Build

> The Gradle wrapper **jar** (`gradle/wrapper/gradle-wrapper.jar`) is a binary and is **not** checked into this archive. To regenerate it, open the project in **Android Studio** (it will offer to "Use Gradle wrapper" automatically) **or** run, once, on a machine that already has Gradle installed:

```sh
gradle wrapper --gradle-version 8.10.2
```

The wrapper *scripts* (`gradlew`, `gradlew.bat`) and `gradle-wrapper.properties` are included; only the jar is missing.

Requirements:
- JDK 17 (Android Studio Flamingo+ ships with one)
- Android SDK Platform 36 and Build-Tools 36.x
- Android NDK is **not** required — the youtubedl-android library ships prebuilt `.so` files for the three ABIs filtered in `app/build.gradle.kts`

Build commands (from the project root):

```sh
# Debug APK
./gradlew :app:assembleDebug
# Output: app/build/outputs/apk/debug/app-debug.apk

# Run unit tests (LinkValidator)
./gradlew :app:testDebugUnitTest
```

### Signing a release APK

Create a keystore once (the `.gitignore` excludes keystores):

```sh
keytool -genkey -v -keystore release.keystore -alias video-dl \
        -keyalg RSA -keysize 2048 -validity 10000
```

Then add, in your home `~/.gradle/gradle.properties` (NOT in the repo):

```properties
VIDEO_DL_STORE_FILE=/absolute/path/to/release.keystore
VIDEO_DL_STORE_PASSWORD=********
VIDEO_DL_KEY_ALIAS=video-dl
VIDEO_DL_KEY_PASSWORD=********
```

The `signingConfigs` block in `app/build.gradle.kts` already wires these properties in.

## Supported links

| Platform | Hosts |
|---|---|
| Facebook | `facebook.com`, `fb.watch` |
| Twitter/X | `twitter.com`, `x.com` |
| Instagram | `instagram.com` |
| TikTok | `tiktok.com` |

Hosts are matched on the parsed host, not on a substring of the whole URL, so look-alikes like `notx.com` or `facebook.com.evil.tld` are correctly rejected. Subdomains (`www.`, `m.`, `vm.`, `vt.`) are accepted.

## Permissions

`INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS` (asked on Android 13+, downloads still work if denied), `WRITE_EXTERNAL_STORAGE` with `maxSdkVersion="28"` (asked on Android 8–9). `MANAGE_EXTERNAL_STORAGE` is **never** requested.

## Folder layout

```
VideoDownloader/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── gradle/                                # version catalog + wrapper
├── gradlew, gradlew.bat
├── README.md
├── CHECKLIST.md                           # section-10 final test checklist
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── java/com/example/videodownloader/
        │   │   ├── VideoDownloaderApp.kt
        │   │   ├── MainActivity.kt
        │   │   ├── model/{DownloadState,DownloadError}.kt
        │   │   ├── data/{LinkValidator,SettingsRepository,
        │   │   │         DownloadRepository,MediaStoreSaver}.kt
        │   │   ├── util/NetworkUtil.kt
        │   │   ├── service/DownloadService.kt
        │   │   └── ui/{DownloadScreen,DownloadViewModel}.kt
        │   │              theme/{Color,Theme,Type}.kt
        │   └── res/
        │       ├── values/{strings,colors,themes}.xml
        │       ├── values-night/themes.xml
        │       ├── drawable/ic_launcher_foreground.xml
        │       ├── mipmap-anydpi-v26/ic_launcher{,_round}.xml
        │       └── xml/{backup_rules,data_extraction_rules}.xml
        └── test/java/com/example/videodownloader/LinkValidatorTest.kt
```

## Notes / assumptions

- The `youtubedl-android` library by `junkfood02` is the actively-maintained fork of the original `yaqub-youtubedl-android`; its API surface (`YoutubeDL.getInstance().init / download / updateYoutubeDL / getVersion`, `YoutubeDL.Request`, `YoutubeDL.Callback`, `YoutubeDL.Response`, `YoutubeDL.UpdateChannel`) is used exactly as documented in that project's README. If the API shape has shifted in a minor patch, the only edits needed are in `DownloadRepository.kt`.
- The download runs inside a foreground service of type `dataSync` so it survives the user leaving the app, and the service shares state with the UI through a singleton `StateFlow` in `DownloadRepository` (so the ViewModel and the service never need a binder dance).
- The download logic mirrors section 6 of the blueprint: temp folder in cache → `bv*[ext=mp4]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b` + `--merge-output-format mp4` + `--no-playlist` → copy to MediaStore Downloads (`RELATIVE_PATH = Download/Download Videos`, `IS_PENDING` while writing) on Android 10+, or public Downloads + `MediaScannerConnection.scanFile` on Android 8–9 → delete temp.
