# Secret Squirrel release shrinking rules.
# The app uses no reflection-based serialization; org.json is handled explicitly.

# Keep the local tamper/integrity verifiers named so release diagnostics and
# binary integrity checks remain identifiable after shrinking.
-keep class au.com.whiterabbit.secretsquirrels.AppIntegrityVerifier { *; }
-keep class au.com.whiterabbit.secretsquirrels.SecurityGuard { *; }

# Keep the certificate pinning policy named and intact so the pin set and rotation
# deadline remain auditable in the release APK.
-keep class au.com.whiterabbit.secretsquirrels.CertificatePinner { *; }

# Candidate encrypted-messaging transport is loaded by name only when compiled in.
-keep class au.com.whiterabbit.secretsquirrels.transport.SecureTextBridge { *; }
-keep class au.com.whiterabbit.secretsquirrels.transport.secure.** { *; }
-keep class au.com.whiterabbit.secretsquirrels.messaging.SecurePushService { *; }

# JNA is called from native code and reads fields (for example Pointer.peer) by name;
# Rust/UniFFI structures are mapped by @Structure.FieldOrder field names. Keep both intact.
-keep class com.sun.jna.** { *; }
-keep interface com.sun.jna.** { *; }
-keep class au.com.whiterabbit.secretsquirrels.mls.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-dontwarn java.awt.**

# WebRTC's native code finds its Java classes and methods by name.
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# Top Secret (embedded Tor) is loaded by class name through TopSecretBridge reflection.
# Without this rule R8 renames it, the lookup fails, and Top Secret fails open to a
# direct connection (found by the Mad Hatter 0.5.0 crypto review, 2026-12-28).
-keep class au.com.whiterabbit.secretsquirrels.transport.topsecret.** { *; }
