# Add project specific ProGuard rules here.

# The launcher and its game activities are entry points (manifest, native glue, reflection done by
# the Java engine). Keep them whole so an R8 release cannot rename or remove anything Horizon needs.
-keep class com.domrei.launcher.** { *; }
