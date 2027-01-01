-keep class com.doutelly.tv.model.** { *; }
-keep class com.doutelly.tv.account.** { *; }
-keep class com.doutelly.tv.update.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.doutelly.tv.engine.DouyinWebEngine$MainJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.doutelly.tv.engine.DouyinWebEngine$SsoJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.doutelly.tv.engine.DouyinWebEngine$LiveJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
