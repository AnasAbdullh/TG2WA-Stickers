-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# FFmpegKit & SmartException (JNI & reflection callbacks)
-keep class com.arthenica.ffmpegkit.** { *; }
-dontwarn com.arthenica.ffmpegkit.**
-keep class com.arthenica.smartexception.** { *; }
-dontwarn com.arthenica.smartexception.**

# WhatsApp ContentProvider & export integration
-keep class * extends android.content.ContentProvider { *; }
-keep class com.tg2wa.stickers.whatsapp.** { *; }

# Sticker pack data models, JSON DTOs & Room entities
-keep class com.tg2wa.stickers.data.remote.dto.** { *; }
-keep class com.tg2wa.stickers.data.backup.** { *; }
-keep class com.tg2wa.stickers.domain.model.** { *; }
-keep class com.tg2wa.stickers.data.local.** { *; }
-keep class com.tg2wa.stickers.update.** { *; }
-keep class com.tg2wa.stickers.reporting.** { *; }

# Saved Telegram pack preferences JSON model & serializer
-keep class com.tg2wa.stickers.SavedTelegramPackRecord { *; }
-keep class com.tg2wa.stickers.SavedTelegramPackRecord$Companion { *; }
-keep class com.tg2wa.stickers.SavedTelegramPackRecord$$serializer { *; }
-keepclassmembers class com.tg2wa.stickers.SavedTelegramPackRecord {
    kotlinx.serialization.KSerializer serializer(...);
}

# Kotlinx Serialization runtime & generated serializers
-keepattributes SourceFile,LineNumberTable
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
