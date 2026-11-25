# Rebuild bundled symbol vectors

Install build-only dependencies with `npm ci` in this directory. These packages are not Android app dependencies.

Download the files below into a separate model directory, preserving the `onnx/` folder:
- `config.json`, `tokenizer_config.json`, `tokenizer.json`, `onnx/model_quantized.onnx`
- Source: `https://huggingface.co/Xenova/paraphrase-multilingual-MiniLM-L12-v2/resolve/2c4055b12046f11709e9df2c122e59ffbdc2f900/`

Run `node generate.mjs "/absolute/path/to/model"`. The script checks model/tokenizer hashes, validates every glyph, then generates vectors, row labels and a manifest. Do not change model revision, pooling, normalization, sequence length or dimension without updating Android inference and generating a new versioned index. The current catalog is a checked-in snapshot of Google's metadata; aliases describe symbols rather than adding runtime keyword rules.

Android inference additionally downloads the original `sentencepiece.bpe.model` from the pinned Sentence Transformers revision in EmbeddingModelStore.kt. Instrumentation reference vectors are kept under androidTest only.
