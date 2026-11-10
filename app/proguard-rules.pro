-keep class com.k2fsa.sherpa.onnx.** { *; }
-keep class com.locusable.cuip.symbols.EmbeddingNative { *; }
-keep class com.locusable.cuip.ai.AnalysisWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class com.locusable.cuip.speech.ContentVectorWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
