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

# Plexora: the Rust side (app/src/android.rs) finds these by name through JNI.
-keep class com.musichub.app.PlaybackBridge { *; }
-keep class com.musichub.app.PlaybackBridge$NowPlaying { *; }
-keep class com.musichub.app.PlaybackService { *; }
# The page calls window.PlexHubBars.insets() (MainActivity.kt).
-keepclassmembers class com.musichub.app.SystemBars {
   @android.webkit.JavascriptInterface <methods>;
}
-keep class com.musichub.app.Aside { *; }
