# MapLibre (native lib + reflection) — keep rules refined when the dependency lands
-keep class org.maplibre.** { *; }
-dontwarn org.maplibre.**

# Keep line numbers so crash stacks retrace to a line (mapping kept per deployed build)
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
