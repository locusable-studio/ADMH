# Third-party components

## Default Android recognizer: SenseVoice Small INT8

Android recognition uses SenseVoice Small INT8 via sherpa-onnx 2.0.1.

Official AAR: https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.1/sherpa-onnx-2.0.1.aar
AAR SHA-256: a8d09d1d32f3eb8520482c6d3d43fae674681c5b050385967c70a3c2c9bf0ee7
Upstream model: https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17
Download mirror: https://modelscope.cn/models/WEAAEW/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17
[`SpeechModelStore.kt`](../app/src/main/java/com/locusable/admh/speech/SpeechModelStore.kt) pins the revisions, sizes, and SHA-256 hashes. Setup downloads the model files; they are not packaged in the APK.

SenseVoice Small: FunAudioLLM / Alibaba Group. Model license is the FunASR Model Open Source License Agreement linked by the upstream model card (not the code license).
https://huggingface.co/FunAudioLLM/SenseVoiceSmall
https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE

See the [license notices packaged in the APK](../app/src/main/assets/licenses/). For how ADMH stores pending audio and transcripts, see [Data and privacy](../README.md#data-and-privacy).

## Local embeddings

The downloaded embedding model supports local text retrieval.

Sources:
- Model: https://huggingface.co/sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2
- INT8 ONNX export: https://huggingface.co/Xenova/paraphrase-multilingual-MiniLM-L12-v2
- Tokenizer: https://github.com/google/sentencepiece/releases/tag/v0.2.1

Setup downloads the pinned model and tokenizer (123,377,177 bytes) and verifies them with SHA-256. Neither file is packaged in the APK.

The native bridge uses SentencePiece with XLM-R token ID offsets, mean pooling, and L2 normalization. Content embeddings process longer text in chunks.

The native bridge uses `libonnxruntime.so` from the bundled sherpa-onnx AAR. SentencePiece v0.2.1 is statically linked into `libadmh-embedding.so`. Its upstream CMake macro-prefix-map flag was changed to a quoted compile option to support paths with spaces.

The embedding bridge accepts up to 20 texts per invocation. ONNX Runtime uses sequential execution with one intra-op thread and disables the CPU memory arena and memory pattern optimization. The embedding session can stay warm while recording or be released after idle time or under memory pressure.

A November 2026 debug instrumentation test on Xiaomi lancelot / LineageOS 24 (API 37) measured 4,548 ms for cold initialization and embedding nine Chinese phrases. Whole-process PSS was 75,429 KiB at baseline, 352,755 KiB at sampled peak, and 136,128 KiB after session release. Each embedding had cosine similarity above 0.99 with its desktop reference. These are historical measurements on one device, not current performance guarantees.

## Interface icons

The journal and settings use Android vector drawables adapted from Lucide. The [license notice](../app/src/main/assets/licenses/lucide.txt) is included in the APK.
