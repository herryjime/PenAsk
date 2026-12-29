# ScreenAsk ProGuard / R8 混淆规则
# 保留后续 kotlinx.serialization 与 WebView JS Bridge 注解方法
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
