# Whisper dependency

whisper.cpp v1.8.7, commit `48f628a84833905ee4a0658ee6d4a5c915ce1997`.
Source: https://github.com/ggml-org/whisper.cpp
Only the build inputs (CMake, cmake, include, src, ggml) are vendored. MIT license is preserved and packaged in APK assets.

Whisper multilingual Base upstream: https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin
Runtime download uses a pinned ModelScope community mirror, verified against the upstream SHA-256:
https://modelscope.cn/models/cjc1887415157/whisper.cpp/resolve/ac12dbec310c2fd6e67398e808c40d80210ce4d0/ggml-base.bin
Size: 147951465 bytes.
SHA-256: 60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe
No model is bundled in the APK. Downloads are staged, checked, then atomically renamed in noBackupFilesDir.

The instrumentation-only Chinese WAV fixture comes from FunASR's public tutorial:
https://modelscope.github.io/FunASR/tutorial.html
https://isv-data.oss-cn-hangzhou.aliyuncs.com/ics/MaaS/ASR/test_audio/asr_example_zh.wav
It is not included in the production APK. The device test requires first downloading the model in Cuip.

## Default Android recognizer: SenseVoice Small INT8

As of this change, the default is SenseVoice Small INT8 via sherpa-onnx 2.0.1. Whisper is retained for benchmark comparison; its previous model is not deleted from existing devices.

Official AAR: https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.1/sherpa-onnx-2.0.1.aar
AAR SHA-256: a8d09d1d32f3eb8520482c6d3d43fae674681c5b050385967c70a3c2c9bf0ee7
Upstream model: https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17
Download mirror: https://modelscope.cn/models/WEAAEW/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17
The two pinned revisions, sizes and SHA-256 hashes are in ModelStore.kt. Model files are downloaded after installation, not included in the APK.

SenseVoice Small: FunAudioLLM / Alibaba Group. Model license is the FunASR Model Open Source License Agreement linked by the upstream model card (not the code license).
https://huggingface.co/FunAudioLLM/SenseVoiceSmall
https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE
Runtime and model licenses are packaged in assets/licenses. JNI classes are retained by app/proguard-rules.pro.

On Xiaomi lancelot, a 5.5-second public Chinese sample took 10.22 seconds with Whisper Base (including model loading). SenseVoice INT8 with 4 threads took 4.52 seconds to load and 0.73 / 0.86 seconds to decode. SenseVoice recognized 达摩院 correctly on this sample; this is not a broad accuracy benchmark.
Models preload while recording and remain cached for two idle minutes. Native access and eviction are serialized. Android microphone recordings and transcripts are not persisted.

## Local item symbols (2026-11-07)

The APK includes the complete Google Material Symbols Rounded metadata snapshot: 3,940 canonical symbols. Every codepoint was checked against the bundled static font, including supplementary-plane glyphs. Existing 18-icon identifiers returned by cloud AI are no longer used. Without a downloaded model, every item uses the package fallback.

Sources:
- Font (24px, weight 400, FILL 0, GRAD 0, v384): https://fonts.gstatic.com/s/materialsymbolsrounded/v384/syl0-zNym6YjUruM-QrEh7-nyTnjDwKNJ_190FjpZIvDmUSVOK7BDB_Qb9vUSzq3wzLK-P0J-V_Zs-QtQth3-jOcbTCVpeRL2w5rwZu2rIelXxI.ttf
- Official metadata: https://fonts.google.com/metadata/icons?key=material_symbols&incomplete=true
- Model: https://huggingface.co/sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2
- INT8 ONNX export: https://huggingface.co/Xenova/paraphrase-multilingual-MiniLM-L12-v2
- Tokenizer: https://github.com/google/sentencepiece/releases/tag/v0.2.1

Model + tokenizer download: 123,377,177 bytes. Neither file is packaged in the APK. Downloads use pinned revisions and SHA-256 verification before activation. The settings button is opt-in; cancellation/failure removes incomplete files. Removing the model disables matching for new items; saved symbols remain visible. Matching runs once during item analysis, before the final item metadata write. Lists render saved symbols without loading the embedding model. Startup and model downloads never scan or rematch historical records; the legacy refresh job is cancelled on startup.

The bundled index has 4,106 normalized 384-dimensional float32 vectors (6,306,816 bytes), including individual Chinese aliases. The font is 1,220,312 bytes. All model/index/tokenizer/font hashes and pooling details are recorded in assets/symbols/manifest.json. Both Android and the offline generator use mean pooling, L2 normalization, and a maximum of 64 tokens. Android uses the original SentencePiece model with XLM-R token ID offsets, not a handwritten approximation.

The native bridge dynamically loads the existing sherpa-onnx AAR's libonnxruntime.so with C API v17. No second ONNX runtime or additional Java ML runtime is bundled. SentencePiece v0.2.1 is statically linked into libcuip-embedding.so (approximately 1.9 MB per ABI). Its upstream CMake macro-prefix-map flag was changed to a quoted compile option to support paths with spaces; only the embedding and Whisper Android targets are built.

Resource bounds:
- At most 20 item names per invocation; two CPU threads; CPU arena/memory pattern disabled.
- The recognizer is released before embedding, under its inference mutex; speech and embedding sessions do not overlap.
- Tokenizer, tensors, session and environment are released on both success and failure.
- Vector index is memory-mapped; no HNSW graph, Room migration or vector database dependency. Matching happens in background workers, not Compose.
- A low-confidence result uses the package symbol. Thresholds (0.86 absolute, or 0.70 with a 0.06 distinct-icon margin) are initial heuristics validated on a small fixture, not a general accuracy guarantee.

Device evidence: Xiaomi lancelot / LineageOS 24 API 37, debug instrumentation, 9 Chinese phrases. Cold model initialization + all 9 embeddings: 4,548 ms. Total process PSS: baseline 75,429 KiB, sampled peak 352,755 KiB, after session release 136,128 KiB. These are whole-test-process PSS measurements, not model weight size or a guarantee for every workload. Every Android embedding had cosine similarity > 0.99 with desktop reference inference. Real matching tests include modified names and a low-confidence fallback. Model resources do not remain loaded while browsing.

Research alternatives checked against primary documentation: multilingual E5, BGE-small-zh, Google's EmbeddingGemma family, Jina v5 nano, Qwen3-Embedding; ObjectBox HNSW and sqlite-vec for storage. MiniLM is a mature multilingual baseline, not the newest model. For this bounded static icon index, exact scans avoid graph metadata and native SQLite integration. A future model choice must ship its own matching precomputed vectors; indices from different models cannot be mixed.
