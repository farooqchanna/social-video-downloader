# youtubedl-android: keep the JNI entry points and the library's public API.
# The junkfood02 fork keeps the historical com.yausername.* packages.
-keep class com.yausername.youtubedl_android.** { *; }
-keep class com.yausername.ffmpeg.** { *; }
-keep class com.yausername.youtubedl_android.YoutubeDL { *; }
-keep class com.yausername.youtubedl_android.YoutubeDL$* { *; }
-keep class com.yausername.youtubedl_android.YoutubeDLRequest { *; }
-keep class com.yausername.youtubedl_android.YoutubeDLResponse { *; }
-keep class com.yausername.youtubedl_android.mapper.** { *; }

# Kotlin metadata — keep so reflection-based code paths still work.
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions

# Keep Compose runtime — already covered by the compose proguard rules
# pulled in by the AGP compose plugin, but restate defensively.
-dontwarn androidx.compose.**
