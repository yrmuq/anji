# Preserve line numbers for readable crash reports without disabling optimization.
-keepattributes SourceFile,LineNumberTable

# Keep enum constant names & lookup methods used by SharedPreferences and savedInstanceState.
-keep enum com.yrmuq.anji.** { *; }

# OkHttp optional platform integrations that are absent on Android.
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
