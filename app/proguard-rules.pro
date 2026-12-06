# ProGuard / R8 Rules for Zero Lag Live Studio

# Room Database
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**
-keep class com.zerolag.livestudio.data.models.** { *; }
-keep class com.zerolag.livestudio.data.database.** { *; }

# MediaCodec / Native Media
-keep class android.media.** { *; }

# Remote Control HTTP Server & QR Code
-keep class fi.iki.elonen.** { *; }
-dontwarn fi.iki.elonen.**
-keep class com.google.zxing.** { *; }

# Keep annotations and readable line numbers for CrashReportManager
-keepattributes SourceFile,LineNumberTable
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}

# WorkManager Workers
-keep class com.zerolag.livestudio.update.AppUpdateCheckWorker { *; }
