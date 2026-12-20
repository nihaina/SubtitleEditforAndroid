# Room constructs generated implementations (including WorkManager's database) by reflection.
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}

# ML Kit discovers these registrars from manifest metadata and instantiates them by name.
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    public <init>();
}

# WorkManager also instantiates the input merger recorded in each WorkSpec.
-keep class * extends androidx.work.InputMerger {
    public <init>();
}

# Native inference code looks up configuration fields, constructors and result types by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class ai.onnxruntime.** { *; }
-keep class com.subtitleedit.util.FunAsrNative { *; }
-keep class com.subtitleedit.util.FunAsrQnnCompiler { *; }
-keep class com.subtitleedit.util.FunAsrCancellation { *; }

# libmpv calls back into static methods on MPVLib.
-keep class com.subtitleedit.mpv.MPVLib { *; }

# 7-Zip throws this exception directly via JNI ThrowNew.
-keep class com.subtitleedit.util.ArchivePasswordRequiredException {
    <init>(java.lang.String);
}

# TagLib constructs these directly in media_tags_jni.cpp.
-keep class com.subtitleedit.MediaTagPicture {
    <init>(byte[], java.lang.String, java.lang.String, java.lang.String);
}

# local_llama_jni.cpp resolves the callback methods on the implementing classes.
-keep interface com.subtitleedit.localllm.LocalLlmNative$Callback { *; }
-keep interface com.subtitleedit.localllm.LocalLlmNative$LoadCallback { *; }
-keepclassmembers class * implements com.subtitleedit.localllm.LocalLlmNative$Callback {
    void onDelta(java.lang.String);
    void onComplete(int, java.lang.String, java.lang.String, int, long);
}
-keepclassmembers class * implements com.subtitleedit.localllm.LocalLlmNative$LoadCallback {
    void onProgress(float);
}
