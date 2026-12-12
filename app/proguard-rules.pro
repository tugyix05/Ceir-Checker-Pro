# JS bridge methods called from content.js by name
-keepclassmembers class com.myokooo.ceir.MainActivity$* {
    @android.webkit.JavascriptInterface <methods>;
}
# Room entities / DAOs (reflection)
-keep class com.myokooo.ceir.data.** { *; }
# WorkManager workers instantiated by class name
-keep class com.myokooo.ceir.sync.** { *; }
-keep class io.github.jan.supabase.** { *; }
-keep class io.ktor.** { *; }
-dontwarn org.bouncycastle.**
