# SubStream Browser — R8 / ProGuard Keep Rules

# Mozilla GeckoView JNI & delegates
-keep class org.mozilla.geckoview.** { *; }
-keep class org.mozilla.gecko.** { *; }
-dontwarn org.mozilla.**

# AndroidX Media3 & Jellyfin FFmpeg decoder
-keep class androidx.media3.** { *; }
-keep class org.jellyfin.media3.** { *; }
-dontwarn androidx.media3.**

# Google ML Kit On-Device Translate
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.mlkit.**

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.substream.browser.model.**$$serializer { *; }
-keepclassmembers class com.substream.browser.model.** {
    *** Companion;
}

# Whisper.cpp JNI
-keep class dev.ffmpegkit.** { *; }
-dontwarn dev.ffmpegkit.**

# LiteRT-LM JNI
-keep class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**

# libtorrent4j SWIG JNI
-keep class org.libtorrent4j.** { *; }
-dontwarn org.libtorrent4j.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
