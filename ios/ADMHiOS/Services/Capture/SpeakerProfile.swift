import AVFoundation
import CryptoKit

enum SpeakerFailure: LocalizedError {
    case invalidDownload, shortSample(Int), inconsistent
    var errorDescription: String? {
        switch self {
        case .invalidDownload: String(localized: "声纹模型校验失败。")
        case .shortSample(let seconds): String(localized: "有效语音太短，请朗读至少 \(seconds) 秒。")
        case .inconsistent: String(localized: "三次样本的声音不一致，请重新录制。")
        }
    }
}

enum SpeakerProfile {
    static let directory = URL.applicationSupportDirectory.appending(path: "ADMH/speaker")
    static let model = directory.appending(path: "model.onnx")
    static let segmentation = directory.appending(path: "segmentation.onnx")
    static var installed: Bool { [model, segmentation].allSatisfy { FileManager.default.fileExists(atPath: $0.path) } }

    static var assets: [ModelAsset] { [
        ModelAsset(model, "https://huggingface.co/csukuangfj/speaker-embedding-models/resolve/8be2a75/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx", 28281164, "aa3cfc16963a10586a9393f5035d6d6b57e98d358b347f80c2a30bf4f00ceba2"),
        ModelAsset(segmentation, "https://huggingface.co/csukuangfj/sherpa-onnx-pyannote-segmentation-3-0/resolve/9403a6902bb58e3d5ae8c7e77c3422de279db2e0/model.onnx", 5992913, "220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079")
    ] }

    static func samples(_ url: URL) throws -> [Float] {
        let file = try AVAudioFile(forReading: url, commonFormat: .pcmFormatFloat32, interleaved: false)
        if file.length == 0 { return [] }
        guard file.processingFormat.sampleRate == 16000, file.length > 0, file.length <= Int64(UInt32.max),
              let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: AVAudioFrameCount(file.length)) else { throw CocoaError(.fileReadCorruptFile) }
        try file.read(into: buffer)
        guard let channel = buffer.floatChannelData?[0] else { throw CocoaError(.fileReadCorruptFile) }
        return Array(UnsafeBufferPointer(start: channel, count: Int(buffer.frameLength)))
    }

    static func register(_ parts: [[Float]]) throws {
        guard parts.count == 3, parts.allSatisfy({ $0.count == parts[0].count }) else { throw SpeakerFailure.inconsistent }
        for i in parts.indices {
            for j in 0..<i where SpeakerEmbedding.similarity(parts[i], parts[j]) < 0.60 { throw SpeakerFailure.inconsistent }
        }
        guard let vector = SpeakerEmbedding.normalized(parts[0].indices.map { i in parts.reduce(0) { $0 + $1[i] } }) else { throw SpeakerFailure.inconsistent }
        try JournalDatabase.shared.get().set(JSONEncoder().encode(vector), for: "speakerProfile")
    }

    static func identify(_ url: URL) async -> [SpeakerTurn]? {
        guard UserDefaults.standard.bool(forKey: "speakerEnabled"), installed,
              let data = try? JournalDatabase.shared.get().data("speakerProfile"), let profile = try? JSONDecoder().decode([Float].self, from: data) else { return nil }
        return await Task.detached(priority: .utility) {
            guard let audio = try? samples(url) else { return nil }
            return SpeakerEmbedding.turns(model: model, segmentation: segmentation, samples: audio, profile: profile)
        }.value
    }
}
