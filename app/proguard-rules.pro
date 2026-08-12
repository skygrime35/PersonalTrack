# MapLibre (native lib + reflection) — keep rules refined when the dependency lands
-keep class org.maplibre.** { *; }
-dontwarn org.maplibre.**

# Terrain3dWebView's JS bridge: WebView.addJavascriptInterface exposes @JavascriptInterface
# methods to app.js by their exact runtime name via reflection. The @Keep annotation on the class
# already covers this through androidx-annotation's consumer rules — this explicit rule is
# belt-and-suspenders in case that annotation-driven keep ever stops applying.
-keepclassmembers class com.personaltrack.ui.terrain3d.TerrainBridge {
    @android.webkit.JavascriptInterface <methods>;
}
