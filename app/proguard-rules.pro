# GeckoView 自带 consumer proguard 规则；桥接回调保留
-keep class org.mozilla.geckoview.** { *; }
-keepattributes JavascriptInterface
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
