-dontwarn io.github.libxposed.annotation.**
-adaptresourcefilecontents META-INF/xposed/java_init.list
-keep,allowoptimization,allowobfuscation public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
}

# Preserve JNI bridge for llama.cpp local SLM
-keep class com.lspledger.app.engine.LocalSlmNative {
    native <methods>;
}

# Preserve ONNX Runtime Java/JNI bindings
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Preserve DexKit JNI bindings
-keep class org.luckypray.dexkit.** { *; }
-dontwarn org.luckypray.dexkit.**

# Preserve JExcelAPI (.xls reader)
-keep class jxl.** { *; }
-dontwarn jxl.**
-dontwarn org.apache.log4j.**

# Preserve JobService & ContentProvider entry points
-keep class com.lspledger.app.sync.WebDavSyncJobService { *; }
-keep class com.lspledger.app.ipc.BillIngestProvider { *; }
-keep class com.lspledger.app.overlay.FloatingConfirmService { *; }
