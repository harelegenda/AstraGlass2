# Library consumer rules cover Room, Media3, kotlinx-serialization, OkHttp and WorkManager.

# Keep metadata DTOs, companions and generated serializers stable in minified builds.
# Includes TmdbSearchSignals.popularity/vote_count and its generated serializer.
# This also covers future serialization models added to the metadata package.
-keep class org.imdtv.iptvtv.data.metadata.** { *; }

# smbj (recordings on a network share): Kerberos (org.ietf.jgss) and mbassador's EL filters are never used on Android.
-dontwarn javax.el.**
-dontwarn org.ietf.jgss.**
# smbj's event bus finds its @Handler methods by reflection.
-keepclassmembers class * { @net.engio.mbassy.listener.Handler *; }
# mbassador creates its handler invocations (ReflectiveHandlerInvocation etc.) by reflection on their (SubscriptionContext) constructors;
# R8 stripped them in release builds, so every SMB connection failed ("did not specify the necessary constructor").
-keep class net.engio.mbassy.** { *; }

# Encrypted, process-local remote catalogue staging uses Object{Input,Output}Stream.
-keep class org.imdtv.iptvtv.data.model.Category { *; }
-keep class org.imdtv.iptvtv.data.model.Channel { *; }
-keep class org.imdtv.iptvtv.data.model.Movie { *; }
-keep class org.imdtv.iptvtv.data.model.Series { *; }
-keep class org.imdtv.iptvtv.data.source.Drm { *; }
