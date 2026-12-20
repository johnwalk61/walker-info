# OSMDroid keep rules
-keep class org.osmdroid.** { public <fields>; public <methods>; }
-dontwarn org.osmdroid.**

# OkHttp keep rules
-dontwarn okhttp3.**
-dontwarn okio.**

# Security Crypto / Tink compile-only annotations
-dontwarn com.google.errorprone.annotations.**

# Glance keep rules
-keep class * implements androidx.glance.appwidget.action.ActionCallback { public <init>(); }
