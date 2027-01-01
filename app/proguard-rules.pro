# Xray-core / Go JNI bindings (libv2ray.aar)
-keep class go.** { *; }
-keep class libv2ray.** { *; }
-keepclassmembers class libv2ray.** { *; }
-keepclassmembers class go.** { *; }
-dontwarn go.**
-dontwarn libv2ray.**

# OkHttp & networking
-dontwarn okhttp3.**
-dontwarn okio.**
-keepattributes Signature,InnerClasses,EnclosingMethod,AnnotationDefault,*Annotation*

# Glance action callbacks are instantiated by class name from the
# RemoteViews intent; obfuscating/renaming breaks widget taps in release.
-keep class app.subscanner.android.widget.ToggleVpnAction { *; }

# App models & BuildConfig referenced by updater/backup/bridge
-keep class app.subscanner.android.BuildConfig { *; }
-keep class app.subscanner.android.core.** { *; }
-keep class app.subscanner.android.firefox.FirefoxCoreManager { *; }
-keepclassmembers class app.subscanner.android.firefox.** {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface

# UI enum class names must stay stable across releases: saved-instance-state
# bundles retained across an in-app update reference them, and an R8 rename
# crashes unparcelling on launch (1.4.3 launch crash).
-keepnames class app.subscanner.android.ui.** extends java.lang.Enum
-keepclassmembers class app.subscanner.android.ui.** extends java.lang.Enum { *; }

# Hotfix 1.4.4: keep the whole UI layer unrenamed. The 1.4.3 launch crash
# after update is consistent with R8 renaming UI classes referenced from
# retained saved state; a working build matters more than the size saving.
-keep class app.subscanner.android.ui.** { *; }
