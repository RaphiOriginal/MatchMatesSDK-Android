# kotlinx.serialization keeps its generated serializers via the rules shipped with the library.
# The SDK's own models are serialized (upload queue, group store): keep their serializers.
-keepclassmembers class ch.matchmates.sdk.** {
    *** Companion;
}
-keepclasseswithmembers class ch.matchmates.sdk.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class ch.matchmates.api.** {
    *** Companion;
}
-keepclasseswithmembers class ch.matchmates.api.** {
    kotlinx.serialization.KSerializer serializer(...);
}
