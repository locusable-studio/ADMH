-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static int println(...);
}

-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class com.locusable.admh.symbols.EmbeddingNative { *; }
-keep class com.locusable.admh.ai.AnalysisWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.locusable.admh.speech.ContentVectorWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
