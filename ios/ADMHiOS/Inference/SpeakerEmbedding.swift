import Foundation

public enum SpeakerEmbedding {
    public static func extract(model: URL, samples: [Float], rate: Int32) -> [Float]? {
        let extractor = model.path.withCString { path in
            "cpu".withCString { provider in
                var config = SherpaOnnxSpeakerEmbeddingExtractorConfig(model: path, num_threads: 2, debug: 0, provider: provider)
                return SherpaOnnxCreateSpeakerEmbeddingExtractor(&config)
            }
        }
        guard let extractor else { return nil }
        defer { SherpaOnnxDestroySpeakerEmbeddingExtractor(extractor) }
        guard let stream = SherpaOnnxSpeakerEmbeddingExtractorCreateStream(extractor) else { return nil }
        defer { SherpaOnnxDestroyOnlineStream(stream) }
        samples.withUnsafeBufferPointer {
            SherpaOnnxOnlineStreamAcceptWaveform(stream, rate, $0.baseAddress, Int32($0.count))
        }
        SherpaOnnxOnlineStreamInputFinished(stream)
        guard SherpaOnnxSpeakerEmbeddingExtractorIsReady(extractor, stream) != 0,
              let vector = SherpaOnnxSpeakerEmbeddingExtractorComputeEmbedding(extractor, stream) else { return nil }
        defer { SherpaOnnxSpeakerEmbeddingExtractorDestroyEmbedding(vector) }
        let values = Array(UnsafeBufferPointer(start: vector, count: Int(SherpaOnnxSpeakerEmbeddingExtractorDim(extractor))))
        return normalized(values)
    }

    public static func normalized(_ values: [Float]) -> [Float]? {
        let norm = sqrt(values.reduce(0) { $0 + $1 * $1 })
        guard norm.isFinite, norm > 0.000001 else { return nil }
        return values.map { $0 / norm }
    }

    public static func similarity(_ a: [Float], _ b: [Float]) -> Float {
        guard a.count == b.count else { return -1 }
        return zip(a, b).reduce(0) { $0 + $1.0 * $1.1 }
    }
}

public struct SpeakerTurn: Codable {
    public let start: Float
    public let end: Float
    public let cluster: Int
    public let isSelf: Bool
    public let score: Float?
}

extension SpeakerEmbedding {
    public static func turns(model: URL, segmentation: URL, samples: [Float], profile: [Float]) -> [SpeakerTurn] {
        let engine = model.path.withCString { embeddingPath in
            segmentation.path.withCString { segmentationPath in
                "cpu".withCString { provider in
                    var config = SherpaOnnxOfflineSpeakerDiarizationConfig()
                    config.embedding.model = embeddingPath
                    config.embedding.provider = provider
                    config.embedding.num_threads = 2
                    config.segmentation.pyannote.model = segmentationPath
                    config.segmentation.provider = provider
                    config.segmentation.num_threads = 2
                    config.clustering.num_clusters = -1
                    config.clustering.threshold = 0.5
                    config.min_duration_on = 0.2
                    config.min_duration_off = 0.3
                    return SherpaOnnxCreateOfflineSpeakerDiarization(&config)
                }
            }
        }
        guard let engine else { return [] }
        defer { SherpaOnnxDestroyOfflineSpeakerDiarization(engine) }
        let output = samples.withUnsafeBufferPointer { SherpaOnnxOfflineSpeakerDiarizationProcess(engine, $0.baseAddress, Int32($0.count)) }
        guard let output else { return [] }
        defer { SherpaOnnxOfflineSpeakerDiarizationDestroyResult(output) }
        guard let segments = SherpaOnnxOfflineSpeakerDiarizationResultSortByStartTime(output) else { return [] }
        defer { SherpaOnnxOfflineSpeakerDiarizationDestroySegment(segments) }
        let turns = Array(UnsafeBufferPointer(start: segments, count: Int(SherpaOnnxOfflineSpeakerDiarizationResultGetNumSegments(output))))
        var scores: [Int32: Float] = [:]
        for (speaker, intervals) in Dictionary(grouping: turns, by: { $0.speaker }) {
            var speech: [Float] = []
            for interval in intervals {
                let start = max(0, Int(interval.start * 16000))
                let end = min(samples.count, Int(interval.end * 16000))
                if start < end { speech.append(contentsOf: samples[start..<end]) }
            }
            if speech.count >= 4000, let vector = extract(model: model, samples: speech, rate: 16000) {
                scores[speaker] = similarity(profile, vector)
            }
        }
        return turns.map { SpeakerTurn(start: $0.start, end: $0.end, cluster: Int($0.speaker), isSelf: (scores[$0.speaker] ?? 0) > 0.35, score: scores[$0.speaker]) }
    }
}
