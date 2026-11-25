import Foundation
import MiniLMNative

public enum MiniLM {
    public static func encode(_ text: String, model: URL, tokenizer: URL, fullContent: Bool) -> [Float]? {
        var result = [Float](repeating: 0, count: 384)
        let ok = result.withUnsafeMutableBufferPointer { output in
            ADMHEncodeText(model.path, tokenizer.path, text, fullContent, output.baseAddress)
        }
        return ok ? result : nil
    }
}
