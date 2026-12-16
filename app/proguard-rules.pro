# QuickPDF Office - ProGuard / R8 Rules (Play Store Release)
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Keep ML Kit Text Recognition classes
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

# Keep native models if any
-keep class com.tuananh.quickpdf.model.** { *; }
