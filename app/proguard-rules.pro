# Add project specific ProGuard rules here.
# Keep kotlinx.serialization serializers and core state models if minification is enabled in release builds.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
