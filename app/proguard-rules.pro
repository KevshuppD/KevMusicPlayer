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

# R8 multi-pass optimization enabled for maximum runtime performance in Release builds

# Preserve the line number information and source files for debugging release stack traces
-keepattributes SourceFile,LineNumberTable

# Keep Room entities, DAOs, databases, and serialization models
-keep class com.kevshupp.kevmusicplayer.data.** { *; }
-keep class com.kevshupp.kevmusicplayer.playback.** { *; }
-keep class com.kevshupp.kevmusicplayer.widget.** { *; }

# Preserve anything annotated with Room, Moshi, or Serialization annotations
-keepclassmembers class * {
    @androidx.room.* <fields>;
    @androidx.room.* <methods>;
    @kotlinx.serialization.Serializable *;
}
# Room ya incluye sus propias reglas (consumer rules). Un "-keep class * { ... }" conserva
# TODAS las clases de la app y librerías y anula el shrinking de R8.
-keep @androidx.room.Database class * { *; }
-keep @androidx.room.Dao interface * { *; }
-keep @androidx.room.Entity class * { *; }

# Ignore jaudiotagger Java SE Desktop references in Android builds
-dontwarn javax.swing.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**

# Keep jaudiotagger library classes, interfaces, and all members (especially reflection-instantiated constructors)
-keep class org.jaudiotagger.** { *; }
-keep interface org.jaudiotagger.** { *; }

# OkHttp3 Platform and TLS Rules for secure HTTPS network requests in release mode
-keepattributes Signature, InnerClasses, AnnotationDefault, EnclosingMethod
-keepclassmembers class * extends javax.net.ssl.SSLSocket { *; }
-keepclassmembers class * extends javax.net.ssl.SSLSocketFactory { *; }
-keepclassmembers class * extends javax.net.ssl.X509TrustManager { *; }

# Keep OkHttp classes
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Keep WorkManager InputMergers and public constructors
-keep public class * extends androidx.work.InputMerger {
    public <init>();
}

# Keep WorkManager Worker classes and public constructors
-keep public class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
# TDLib (tdl-coroutines): JNI y DTO deserializados por nombre
-keep class org.drinkless.tdlib.** { *; }
-keep class dev.g000sha256.tdl.dto.** { *; }

# NanoHTTPD (servidor de KevMusic Desktop)
-keep class fi.iki.elonen.** { *; }

# ML Kit (escáner de QR de Amigos) crea sus registradores por reflexión. Con AGP 9, conservar la clase ya no
# conserva el constructor: sin esta regla la 1.28.0 se cerraba al escanear.
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
}
