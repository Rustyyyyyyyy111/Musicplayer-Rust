# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

-keep class * implements androidx.glance.appwidget.action.ActionCallback { public <init>(); }

# Lean Rust Core JNI bridge (hashing, duplicate detection, Smart Mix, lyrics, query, header analysis, EQ DSP)
-keep class com.laughing.musicplayer.nativebridge.RustCoreBridge { *; }
-keep class com.laughing.musicplayer.nativebridge.** { *; }
-keepclasseswithmembernames class com.laughing.musicplayer.nativebridge.** {
    native <methods>;
}

# Room schema v6 entities & generated implementations
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-dontwarn androidx.room.paging.**

# Kotlinx Serialization (Navigation routes, payloads)
-keepattributes *Annotation*, InnerClasses, Signature
-keep,includedescriptorclasses class com.laughing.musicplayer.**$$serializer { *; }
-keepclassmembers class com.laughing.musicplayer.** {
    *** Companion;
}

# TDLib (Telegram native JNI classes)
-keep class org.drinkless.tdlib.** { *; }
-dontwarn org.drinkless.tdlib.**

# NewPipeExtractor / Rhino / Jackson / YouTube extraction
-keep class org.schabi.newpipe.** { *; }
-dontwarn org.schabi.newpipe.**
-dontwarn org.mozilla.javascript.**
-dontwarn javax.annotation.**

# Media3 / ExoPlayer
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Preserve line numbers for readable crash reports
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
