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
