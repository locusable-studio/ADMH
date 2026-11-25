import Foundation
import SherpaOnnxC

public enum VoiceActivity {
    public static func ranges(_ samples: [Float], model: URL) throws -> [Range<Int>] {
        let detector = model.path.withCString { path in
            "cpu".withCString { provider in
                var config = SherpaOnnxVadModelConfig()
                config.sample_rate = 16000
                config.num_threads = 1
                config.provider = provider
                config.silero_vad.model = path
                config.silero_vad.threshold = 0.5
                config.silero_vad.window_size = 512
                config.silero_vad.min_speech_duration = 0.16
                config.silero_vad.min_silence_duration = 1.2
                config.silero_vad.max_speech_duration = 55
                return SherpaOnnxCreateVoiceActivityDetector(&config, 65)
            }
        }
        guard let detector else { throw CocoaError(.fileReadCorruptFile) }
        defer { SherpaOnnxDestroyVoiceActivityDetector(detector) }
        samples.withUnsafeBufferPointer { buffer in
            guard let base = buffer.baseAddress else { return }
            for offset in stride(from: 0, to: buffer.count, by: 512) {
                SherpaOnnxVoiceActivityDetectorAcceptWaveform(detector, base.advanced(by: offset), Int32(min(512, buffer.count - offset)))
            }
        }
        SherpaOnnxVoiceActivityDetectorFlush(detector)
        var ranges: [Range<Int>] = []
        while SherpaOnnxVoiceActivityDetectorEmpty(detector) == 0 {
            guard let segment = SherpaOnnxVoiceActivityDetectorFront(detector) else { break }
            let start = max(ranges.last?.upperBound ?? 0, Int(segment.pointee.start) - 3200)
            let end = min(samples.count, Int(segment.pointee.start) + Int(segment.pointee.n) + 3200)
            if start < end { ranges.append(start..<end) }
            SherpaOnnxDestroySpeechSegment(segment)
            SherpaOnnxVoiceActivityDetectorPop(detector)
        }
        return ranges
    }
}
