# Tink 1.8.0 ships its own consumer ProGuard/R8 rules via META-INF/proguard
# in the tink-android jar, so consumers of :livetv-core need no additional
# rules for the pinned version.

# --- kotlinx.serialization ----------------------------------------------------
# kotlinx-serialization-core ships the generic @Serializable rules; these pin the
# generated serializers + Companions for livetv-core's own models (all under
# app.grainwave.livetv), which R8 cannot see are reached only reflectively from the
# JSON format. Mirrors the org.siloserver.silo rules in the root proguard-rules.pro
# so Phone and TV release builds keep transfer serializers alive in full mode.
-keep,includedescriptorclasses class app.grainwave.livetv.**$$serializer { *; }
-keepclasseswithmembers,includedescriptorclasses class app.grainwave.livetv.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class app.grainwave.livetv.** {
    *** Companion;
}

# --- Media3 FFmpeg audio extension (reflective probe for Live TV sound effects) -
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { *; }
-keep class androidx.media3.decoder.ffmpeg.FfmpegLibrary {
    public static boolean isAvailable();
    public static boolean supportsFormat(java.lang.String);
}
-dontwarn androidx.media3.decoder.ffmpeg.**
