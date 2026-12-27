# Keep Android entry points & system services
-keep public class * extends android.accessibilityservice.AccessibilityService
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.service.quicksettings.TileService
-keep public class * extends android.service.notification.NotificationListenerService
-keep public class * extends android.service.voice.VoiceInteractionService
-keep public class * extends android.service.voice.VoiceInteractionSessionService
-keep public class * extends android.app.Activity

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.aslan.assistant.**$$serializer { *; }
-keep @kotlinx.serialization.Serializable class com.aslan.assistant.** { *; }
-keepclassmembers enum com.aslan.assistant.** { *; }
-keepclassmembers class com.aslan.assistant.** {
    *** Companion;
}
-keepclasseswithmembers class com.aslan.assistant.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
