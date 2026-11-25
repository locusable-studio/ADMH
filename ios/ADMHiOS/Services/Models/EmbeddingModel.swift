import CryptoKit
import Foundation

enum EmbeddingModel {
    static let directory = URL.applicationSupportDirectory.appending(path: "ADMH/models/embedding")
    static let model = directory.appending(path: "model.onnx")
    static let tokenizer = directory.appending(path: "sentencepiece.model")
    static var installed: Bool {
        (try? model.resourceValues(forKeys: [.fileSizeKey]).fileSize) == 118308126 &&
        (try? tokenizer.resourceValues(forKeys: [.fileSizeKey]).fileSize) == 5069051
    }

    static var assets: [ModelAsset] { [
        ModelAsset(model, "https://huggingface.co/Xenova/paraphrase-multilingual-MiniLM-L12-v2/resolve/2c4055b12046f11709e9df2c122e59ffbdc2f900/onnx/model_quantized.onnx", 118308126, "66fc00f5f29afcaff34092e1bdd20008ca3918265a82fb9695a551e510cc4ebc"),
        ModelAsset(tokenizer, "https://huggingface.co/sentence-transformers/paraphrase-multilingual-MiniLM-L12-v2/resolve/e8f8c211226b894fcb81acc59f3b34ba3efd5f42/sentencepiece.bpe.model", 5069051, "cfc8146abe2a0488e9e2a0c56de7952f7c11ab059eca145a0a727afce0db2865")
    ] }

    static func vector(_ text: String, fullContent: Bool) -> [Double]? {
        let index = URL.cachesDirectory.appending(path: "ADMH/minilm-v1")
        let digest = SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
        let url = index.appending(path: digest)
        if fullContent, let data = try? Data(contentsOf: url), data.count == 384 * MemoryLayout<Float>.size {
            return data.withUnsafeBytes { buffer in (0..<384).map { Double(buffer.loadUnaligned(fromByteOffset: $0 * 4, as: Float.self)) } }
        }
        guard let vector = MiniLM.encode(text, model: model, tokenizer: tokenizer, fullContent: fullContent) else { return nil }
        if fullContent {
            try? FileManager.default.createDirectory(at: index, withIntermediateDirectories: true)
            try? vector.withUnsafeBytes { try Data($0).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
        }
        return vector.map(Double.init)
    }
}
