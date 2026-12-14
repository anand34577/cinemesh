# CineMesh release rules.
# The wire codec is hand-written (no reflection), Compose and Media3 ship their own consumer rules,
# so the app needs very little here.


# Keep line numbers for readable stack traces in Play Console, but hide source file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Media3 optional extensions are probed reflectively; absent ones must not fail the build.
-dontwarn androidx.media3.decoder.**
-dontwarn com.google.android.exoplayer2.**

# Media3 finds the FFmpeg audio renderer by name (DefaultRenderersFactory, by reflection); a renamed
# class means AC3/DTS/TrueHD films play silent in release builds only.
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { <init>(...); }
-keep class androidx.media3.decoder.ffmpeg.FfmpegLibrary { *; }
