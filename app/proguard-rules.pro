# Keep kotlinx.serialization and OkHttp-related metadata in release builds.
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
