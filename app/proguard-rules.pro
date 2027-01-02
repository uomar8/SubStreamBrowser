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
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.substream.browser.subtitle.WhisperLib** { *; }
-keep class com.whispercpp.** { *; }
-keep class dev.ffmpegkit.** { *; }
-dontwarn dev.ffmpegkit.**

# LiteRT-LM JNI
-keep class com.google.ai.edge.litertlm.** { *; }
-keepclassmembers class com.google.ai.edge.litertlm.** { *; }
-dontwarn com.google.ai.edge.litertlm.**

# libtorrent4j SWIG JNI
-keep class org.libtorrent4j.** { *; }
-keepclassmembers class org.libtorrent4j.** { *; }
-dontwarn org.libtorrent4j.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**

# Google Cast & Play Services (official android_sender setup rules)
-keep public class com.google.android.gms.common.internal.safeparcel.SafeParcelable { public static final *** NULL; }
-keepnames class * implements android.os.Parcelable
-keepclassmembers class * implements android.os.Parcelable { public static final *** CREATOR; }
-keep @interface com.google.android.gms.common.annotation.KeepName
-keepnames @com.google.android.gms.common.annotation.KeepName class *
-keepclassmembernames class * { @com.google.android.gms.common.annotation.KeepName *; }
-keep @interface com.google.android.gms.common.util.DynamiteApi
-keep public @com.google.android.gms.common.util.DynamiteApi class * { public <fields>; public <methods>; }
-dontwarn android.security.NetworkSecurityPolicy
