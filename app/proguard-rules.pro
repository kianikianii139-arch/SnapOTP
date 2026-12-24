# Preserve ML Kit text recognition & Google Play Services classes
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.tasks.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text_bundled_common.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text_common.** { *; }
-keep class com.google.android.gms.common.** { *; }

# Keep Android service entry points and ViewBinding
-keep class com.snapotp.app.service.** { *; }
-dontwarn com.google.android.gms.**
-dontwarn com.google.mlkit.**
