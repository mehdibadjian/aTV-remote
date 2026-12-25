# Keep kotlinx.serialization serializers for discovery models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class com.atvremote.core.discovery.** {
    kotlinx.serialization.KSerializer serializer(...);
}
