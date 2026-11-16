-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class com.locusable.admh.symbols.EmbeddingNative { *; }
-keep class com.locusable.admh.ai.AnalysisWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.locusable.admh.speech.ContentVectorWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
