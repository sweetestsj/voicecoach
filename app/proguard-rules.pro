# VoiceCoach Release R8 / ProGuard rules
# Keep kotlinx.serialization serializers, Room entities/DAOs/DB impls, and Media3 service entry points.
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt

# kotlinx.serialization runtime & generated serializers
-keep,includedescriptorclasses class com.voicecoach.**$$serializer { *; }
-keepclassmembers class com.voicecoach.** {
    *** Companion;
}
-keepclasseswithmembers class com.voicecoach.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}

# Room entities, DAOs, and generated database implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# Android app components & Media3 service
-keep class com.voicecoach.app.MainActivity { *; }
-keep class com.voicecoach.app.VoiceCoachApplication { *; }
-keep class com.voicecoach.app.audio.DriveMediaSessionService { *; }
-keep class androidx.media3.session.MediaSessionService { *; }
