# ---- BrakeBol R8 rules ----
# Keep source file / line numbers for readable crash logs (mapping.txt is produced by the build)
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*
-renamesourcefileattribute SourceFile

# kotlinx.serialization: keep generated serializers of our DTOs (the library ships the generic rules)
-keep,includedescriptorclasses class com.brakebol.app.data.remote.dto.**$$serializer { *; }
-keepclassmembers class com.brakebol.app.data.remote.dto.** { *** Companion; kotlinx.serialization.KSerializer serializer(...); }
-keepclassmembers @kotlinx.serialization.Serializable class com.brakebol.app.** { *** Companion; }
-keep class com.brakebol.app.ui.navigation.** { *; }

# Retrofit service interfaces + suspend functions under R8 full mode
-keep,allowobfuscation interface com.brakebol.app.data.remote.**Api
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Hilt workers are created reflectively by WorkManager's factory
-keep class * extends androidx.work.ListenableWorker { <init>(...); }
