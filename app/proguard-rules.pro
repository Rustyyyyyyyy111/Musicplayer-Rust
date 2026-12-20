# =============================================================================
# Music Player (com.laughing.musicplayer) — ProGuard / R8 Rules
# =============================================================================
# STATUS: Audited & validated via opt-in `-PverifyR8=true` / `-PverifyShrinkResources=true`.
# DEFAULT PRODUCTION BUILD: isMinifyEnabled = false (app/build.gradle.kts).
# Runtime behavior under R8 shrinking/obfuscation on an arm64-v8a device
# (TDLib callbacks, NewPipeExtractor Rhino JS, Media3 decoders, Glance, Rust JNI)
# has NOT been runtime-verified on physical hardware.
# =============================================================================

# --- Stack traces & debugging ---
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod, Exceptions

# --- Lean Rust Core JNI Bridge (exact symbol preservation) ---
# Must match rust-core/src/bridge/jni_bridge.rs Java_com_laughing_musicplayer_nativebridge_RustCoreBridge_*
-keep class com.laughing.musicplayer.nativebridge.RustCoreBridge {
    native <methods>;
    public static ** INSTANCE;
}
-keepclasseswithmembernames class com.laughing.musicplayer.nativebridge.** {
    native <methods>;
}

# --- Room Schema v6 (Database & Entities) ---
# Note: androidx.room ships consumer rules; retained defensively for reflection safety.
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-dontwarn androidx.room.paging.**

# --- Kotlinx Serialization (Navigation Compose Routes, DataStore & Widget State) ---
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keep,includedescriptorclasses class com.laughing.musicplayer.**$$serializer { *; }
-keepclassmembers class com.laughing.musicplayer.** {
    *** Companion;
}
-keep,includedescriptorclasses @kotlinx.serialization.Serializable class com.laughing.musicplayer.** { *; }
-keepclassmembers @kotlinx.serialization.Serializable class com.laughing.musicplayer.** {
    <fields>;
    public static *** serializer();
}

# --- WorkManager (Reflective Worker Instantiation) ---
-keep class com.laughing.musicplayer.data.youtube.YouTubeDownloadWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# --- Jetpack Glance AppWidgets & ActionCallbacks ---
-keep class * implements androidx.glance.appwidget.action.ActionCallback {
    public <init>();
}
-keep class com.laughing.musicplayer.widget.MiniPlayerWidgetReceiver { public <init>(); }
-keep class com.laughing.musicplayer.widget.LiquidGlassPlaylistWidgetReceiver { public <init>(); }

# --- Media3 / ExoPlayer / Cast / MediaLibraryService ---
# DefaultCastOptionsProvider is loaded reflectively via AndroidManifest meta-data.
-keep class androidx.media3.cast.DefaultCastOptionsProvider { public <init>(); }
-keep class com.laughing.musicplayer.audio.MusicLibraryService { public <init>(); }
# Retained defensively for Media3 reflective extractors/decoders until full R8 runtime testing.
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
-dontwarn com.google.android.gms.cast.**

# --- Telegram TDLib (Native JNI classes, arm64-v8a) ---
# TdApi.* fields and constructors are accessed reflectively from libtdjni.so.
-keep class org.drinkless.tdlib.** { *; }
-dontwarn org.drinkless.tdlib.**

# --- NewPipeExtractor / Rhino JS Engine / Optional Transitive Deps ---
-keep class org.schabi.newpipe.** { *; }
-dontwarn org.schabi.newpipe.**
-dontwarn org.mozilla.javascript.**
-dontwarn javax.annotation.**
-dontwarn javax.script.**
-dontwarn org.jsoup.**
-dontwarn okhttp3.internal.platform.**
