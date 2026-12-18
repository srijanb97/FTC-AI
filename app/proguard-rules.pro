# Preserve LiteRT-LM and LiteRT JNI classes and native bindings
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-dontwarn com.google.ai.edge.litertlm.**
-dontwarn com.google.ai.edge.litert.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
