# ==============================================================================
# AudioMaster Studio — R8 / ProGuard Keep Rules
# ==============================================================================

# 1. Native JNI Engine & C++ -> Kotlin Callbacks (onNativeRenderProgress)
-keep class com.audiomaster.studio.audio.NativeAudioEngine { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# 2. FFmpegKit & SmartException (JNI native bindings + reflection)
-keep class com.arthenica.ffmpegkit.** { *; }
-keep class com.arthenica.smartexception.** { *; }
-dontwarn com.arthenica.ffmpegkit.**
-dontwarn com.arthenica.smartexception.**

# 3. Kotlinx Serialization (@Serializable models & generated serializers)
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.audiomaster.studio.domain.model.**$$serializer { *; }
-keepclassmembers class com.audiomaster.studio.domain.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.audiomaster.studio.domain.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class com.audiomaster.studio.domain.model.** { *; }

# 4. Room Database Entities, DAOs, and Generated Implementations
-keep class * extends androidx.room.RoomDatabase
-keep class com.audiomaster.studio.data.db.** { *; }
-dontwarn androidx.room.paging.**

# 5. WebView & JavaScript Interfaces
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class * extends android.webkit.WebViewClient { *; }
-keep class * extends android.webkit.WebChromeClient { *; }

# 6. CameraX & Coroutines
-keep class androidx.camera.** { *; }
-dontwarn androidx.camera.**
-dontwarn kotlinx.coroutines.**
