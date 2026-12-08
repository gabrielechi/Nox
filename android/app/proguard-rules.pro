# kotlinx.serialization: keep the generated serializers of the protocol classes.
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.**
-keepclassmembers @kotlinx.serialization.Serializable class com.gabrielechi.nox.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.gabrielechi.nox.**$$serializer { *; }
-keepclasseswithmembers class com.gabrielechi.nox.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# BouncyCastle: only the lightweight API is used, by direct reference; algorithm tables are looked up by name.
-keep class org.bouncycastle.crypto.** { *; }
-keep class org.bouncycastle.pqc.crypto.** { *; }
-dontwarn org.bouncycastle.**

# zxcvbn loads its dictionaries from resources.
-keep class com.nulabinc.zxcvbn.** { *; }

# OkHttp
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
