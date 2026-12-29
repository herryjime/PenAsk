# 笔问（PenAsk）ProGuard / R8 混淆与瘦身规则

# 保留注解与内部类元数据（供 kotlinx.serialization 与 Room 使用）
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod

# 保留 WebView JavascriptInterface（若后续扩展 JS 回调）
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# 保留 kotlinx.serialization 序列化模型（如多轮渲染 ConversationTurnUi）
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.screenask.**$$serializer { *; }
-keepclassmembers class com.screenask.** {
    *** Companion;
}
-keepclasseswithmembers class com.screenask.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# 抑制 OkHttp / Okio / 注解库常见的非关键缺失类警告
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
