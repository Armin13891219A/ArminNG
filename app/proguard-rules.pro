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

# App models & BuildConfig referenced by updater/backup/bridge
-keep class app.subscanner.android.BuildConfig { *; }
-keep class app.subscanner.android.core.** { *; }
-keep class app.subscanner.android.firefox.FirefoxCoreManager { *; }
-keepclassmembers class app.subscanner.android.firefox.** {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
