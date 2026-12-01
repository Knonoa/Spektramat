# A plugin is found through ServiceLoader or loaded by the name of its entry
# class, so its contract and its entry survive shrinking.
-keep class com.spektra.latent.plugin.** { *; }
-keep class * implements com.spektra.latent.plugin.SpektraPlugin { *; }
-keep class kotlin.Metadata { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
