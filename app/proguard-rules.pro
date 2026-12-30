# Omnikit release ProGuard / R8 rules

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Retrofit & OkHttp
-keepattributes RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Moshi reflection / generated adapters
-keepclasseswithmembers class * {
    @com.squareup.moshi.JsonClass <fields>;
}
-keepclassmembers class * {
    @com.squareup.moshi.Json <fields>;
}
-keep @com.squareup.moshi.JsonClass class * { *; }
-keep class com.squareup.moshi.** { *; }
-dontwarn com.squareup.moshi.**

# Room entities, DAOs, and Database
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-keepclassmembers @androidx.room.Entity class * { *; }
-keep class com.example.core.database.** { *; }
-dontwarn androidx.room.paging.**

# Kotlinx Coroutines
-dontwarn kotlinx.coroutines.**

# App Update & Server Config JSON models
-keep class com.example.updater.UpdateManifest { *; }
-keep class com.example.updater.AbiApkAsset { *; }
-keep class com.example.features.downloader.ServerConfig { *; }
-keep class com.example.features.downloader.ExtractorEndpoint { *; }
-keep class com.example.features.downloader.FetchedMediaMetadata { *; }
-keep class com.example.features.downloader.MediaQualityOption { *; }

# Firebase Firestore / App Check
-dontwarn com.google.firebase.**
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}
