import Foundation
import SherpaOnnxC

public struct AudioRecognition {
    public let text: String
    public let emotion: String?
    public let event: String?
    public let tokens: [String]
    public let offsets: [Float]
}

public enum SenseVoice {
    public static func recognize(model: URL, tokens: URL, samples: [Float], ranges: [Range<Int>]) throws -> [AudioRecognition] {
        let engine = model.path.withCString { modelPath in tokens.path.withCString { tokensPath in
            "cpu".withCString { cpu in "auto".withCString { language in "greedy_search".withCString { method in
                var config = SherpaOnnxOfflineRecognizerConfig()
                config.feat_config.sample_rate = 16000
                config.feat_config.feature_dim = 80
                config.model_config.sense_voice.model = modelPath
                config.model_config.sense_voice.language = language
                config.model_config.sense_voice.use_itn = 1
                config.model_config.tokens = tokensPath
                config.model_config.provider = cpu
                config.model_config.num_threads = 2
                config.decoding_method = method
                return SherpaOnnxCreateOfflineRecognizer(&config)
            } } }
        } }
        guard let engine else { throw CocoaError(.fileReadCorruptFile) }
        defer { SherpaOnnxDestroyOfflineRecognizer(engine) }
        return try ranges.map { range in
        guard let stream = SherpaOnnxCreateOfflineStream(engine) else { throw CocoaError(.fileReadUnknown) }
        defer { SherpaOnnxDestroyOfflineStream(stream) }
        samples.withUnsafeBufferPointer { SherpaOnnxAcceptWaveformOffline(stream, 16000, $0.baseAddress?.advanced(by: range.lowerBound), Int32(range.count)) }
        SherpaOnnxDecodeOfflineStream(engine, stream)
        guard let result = SherpaOnnxGetOfflineStreamResult(stream) else { throw CocoaError(.fileReadUnknown) }
        defer { SherpaOnnxDestroyOfflineRecognizerResult(result) }
        let raw = result.pointee
        let count = Int(raw.count)
        let words = raw.tokens_arr.map { ptr in (0..<count).map { ptr[$0].map { String(cString: $0) } ?? "" } } ?? []
        let offsets = raw.timestamps.map { ptr in (0..<count).map { ptr[$0] + Float(range.lowerBound) / 16000 } } ?? []
        return AudioRecognition(text: raw.text.map { String(cString: $0) } ?? "",
                                emotion: raw.emotion.map { String(cString: $0) }, event: raw.event.map { String(cString: $0) },
                                tokens: words, offsets: offsets)
        }
    }
}
