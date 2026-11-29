# Files' R8 rules. Libraries that ship consumer rules (Compose, Media3, Coil, DataStore, OkHttp,
# kotlinx-serialization) cover themselves; these cover what Files relies on.

# Routes, locations, the vault index and backups, and saved network locations use
# kotlinx.serialization: keep the generated serializers of our @Serializable classes.
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keepclassmembers @kotlinx.serialization.Serializable class com.iwankurnia.files.** {
    *** Companion;
    static <fields>;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.iwankurnia.files.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.iwankurnia.files.**$$serializer { *; }
-keepclassmembers enum com.iwankurnia.files.** { *; }

# BouncyCastle: JCA providers look algorithms up by class name at runtime (SSH, Send to PC's
# certificate fallback). Shrinking them breaks SFTP in ways only a real connection shows.
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# sshj and smbj build their ciphers, key exchanges, signatures and SMB messages by name/factory.
-keep class net.schmizz.** { *; }
-keep class com.hierynomus.** { *; }
# smbj's event bus (mbassador) finds handlers and builds its subscriptions by reflection.
-keep class net.engio.mbassy.** { *; }
-dontwarn net.engio.mbassy.**
-dontwarn net.schmizz.**
-dontwarn com.hierynomus.**
-dontwarn org.slf4j.**
-dontwarn javax.el.**
-dontwarn org.ietf.jgss.**
-dontwarn sun.security.**
-dontwarn com.jcraft.jzlib.**
-dontwarn net.i2p.crypto.eddsa.**
-keep class net.i2p.crypto.eddsa.** { *; }

# Archives: optional codecs commons-compress can use but we don't ship.
-dontwarn org.brotli.dec.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.objectweb.asm.**
-dontwarn org.apache.commons.compress.harmony.**
-dontwarn org.osgi.**
-keep class org.tukaani.xz.** { *; }
-dontwarn com.github.junrar.**
-keep class com.github.junrar.** { *; }

# NanoHTTPD (Send to PC) is small and partly reflective; keep it whole.
-keep class org.nanohttpd.** { *; }
-keep class fi.iki.elonen.** { *; }
-dontwarn fi.iki.elonen.**

# Crash reports stay readable without shipping a mapping file.
-keepattributes SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile
