# ---- Kotlin metadata retained for reflection / Firestore POJOs ----
-keep class com.scalper.bot.engine.** { *; }
-keep class com.scalper.bot.data.** { *; }
-keep class com.scalper.bot.exchange.** { *; }

# ---- kotlinx.serialization ----
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.scalper.bot.**$$serializer { *; }
-keepclassmembers class com.scalper.bot.** {
    *** Companion;
}
-keepclasseswithmembers class com.scalper.bot.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# ---- OkHttp ----
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**

# ---- Firebase / Firestore model classes ----
-keepclassmembers class com.scalper.bot.** {
  <init>();
  <fields>;
}
