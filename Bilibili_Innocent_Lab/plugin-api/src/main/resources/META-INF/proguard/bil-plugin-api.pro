# Preserve public plugin API classes, interfaces, and enums across R8 shrinking/obfuscation.
-keep class com.bilab.plugin.api.** { *; }
-keep interface com.bilab.plugin.api.** { *; }
-keep enum com.bilab.plugin.api.** { *; }

# Preserve Kotlin stdlib runtime ABI bridged to dynamically loaded Tier-C plugins
# via PluginApiBridgeClassLoader (including DefaultConstructorMarker used by
# PluginManifest and plugin SPI default constructors).
-keep class kotlin.** { *; }
