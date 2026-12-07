# =====================================================================
# AudFrame Release R8 / ProGuard Rules
# =====================================================================

-keepattributes *Annotation*, InnerClasses, Signature, Exceptions

# 1. Kotlinx Serialization (:core-domain, :core-ai, :core-data, :app)
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.audframe.** { *; }
-keep,includedescriptorclasses class com.audframe.**$$serializer { *; }
-keepclassmembers class com.audframe.** {
    *** Companion;
}
-keepclasseswithmembers class com.audframe.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# 2. Room + androidx.sqlite:sqlite-bundled
-keep class com.audframe.core.data.db.AudFrameDatabase { *; }
-keep class * extends androidx.room.RoomDatabase
-keep class com.audframe.core.data.db.**_Impl { *; }
-keep @androidx.room.Entity class com.audframe.core.data.db.entity.** { *; }
-keep @androidx.room.Dao interface com.audframe.core.data.db.dao.** { *; }
-keep class androidx.sqlite.driver.bundled.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class androidx.sqlite.driver.bundled.** {
    native <methods>;
}

# 3. ONNX Runtime (Silero VAD) & Sherpa-ONNX (SenseVoice Offline ASR)
-keep class ai.onnxruntime.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class ai.onnxruntime.** {
    native <methods>;
}
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class com.k2fsa.sherpa.onnx.** {
    native <methods>;
}

# 4. Media3 (ExoPlayer / MediaSessionService / AudioProcessor)
-keep class com.audframe.app.playback.AudFramePlaybackService { *; }
-keep class * extends androidx.media3.session.MediaSessionService {
    public <init>();
}
-keep class androidx.media3.exoplayer.DefaultRenderersFactory { *; }
-keep class androidx.media3.exoplayer.audio.DefaultAudioSink { *; }
-keep class androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor { *; }
-keepclassmembers class androidx.media3.** {
    <init>(...);
}

# 5. WorkManager (ProcessSessionWorker instantiated via reflection)
-keep public class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.audframe.app.pipeline.ProcessSessionWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# 6. CameraX & OkHttp / JVM optional annotation warnings
-keep class androidx.camera.camera2.Camera2Config$DefaultProvider { *; }
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**
-dontwarn okhttp3.internal.platform.**
-dontwarn com.google.errorprone.annotations.**
