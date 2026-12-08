# SmartSpend ProGuard Rules
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes InnerClasses

# Firebase Models & Deserialization
-keep class com.example.smartspend.models.** { *; }

# Firebase
-dontwarn com.google.firebase.**
-dontwarn com.google.android.gms.**
