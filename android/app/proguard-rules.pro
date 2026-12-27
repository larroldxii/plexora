# Called from the page that reads what the Tauri app's page kept (OldApp.kt).
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
