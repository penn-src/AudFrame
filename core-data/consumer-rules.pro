# Consumer ProGuard rules for :core-data

# Kotlinx Serialization models in :core-data and :core-domain
-keepattributes *Annotation*, InnerClasses, Signature
-keep @kotlinx.serialization.Serializable class com.audframe.core.data.** { *; }
-keep,includedescriptorclasses class com.audframe.core.data.**$$serializer { *; }
-keepclassmembers class com.audframe.core.data.** {
    *** Companion;
}

# Room Database, Entities, DAOs, and generated *_Impl classes
-keep class com.audframe.core.data.db.AudFrameDatabase { *; }
-keep class * extends androidx.room.RoomDatabase
-keep class com.audframe.core.data.db.**_Impl { *; }
-keep @androidx.room.Entity class com.audframe.core.data.db.entity.** { *; }
-keep @androidx.room.Dao interface com.audframe.core.data.db.dao.** { *; }
-keepclassmembers class * {
    @androidx.room.TypeConverter <methods>;
}

# androidx.sqlite:sqlite-bundled JNI bridge
-keep class androidx.sqlite.driver.bundled.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class androidx.sqlite.driver.bundled.** {
    native <methods>;
}
