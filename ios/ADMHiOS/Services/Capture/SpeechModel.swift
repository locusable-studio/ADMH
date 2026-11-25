import AVFoundation
import Speech

enum SystemTranscription {
    static func configuredModule() async throws -> SpeechTranscriber {
        guard SpeechTranscriber.isAvailable,
              let locale = await SpeechTranscriber.supportedLocale(equivalentTo: .current) else { throw CaptureError.unavailable }
        return SpeechTranscriber(locale: locale, preset: .timeIndexedProgressiveTranscription)
    }

    static func module() async throws -> SpeechTranscriber {
        let module = try await configuredModule()
        if let request = try await AssetInventory.assetInstallationRequest(supporting: [module]) {
            try await request.downloadAndInstall()
        }
        try Task.checkCancellation()
        return module
    }

    static func file(_ url: URL) async throws -> [TranscriptPart] {
        let module = try await module()
        let analyzer = SpeechAnalyzer(modules: [module])
        let file = try AVAudioFile(forReading: url)
        guard file.length > 0 else { return [] }
        return try await run(module, analyzer: analyzer, update: { _ in }) {
            try await analyzer.start(inputAudioFile: file, finishAfterFile: true)
        }
    }

    static func live(_ segment: AudioSegment, update: @escaping @MainActor (String) -> Void) async throws -> [TranscriptPart] {
        let module = try await module()
        let analyzer = SpeechAnalyzer(modules: [module])
        guard let format = await SpeechAnalyzer.bestAvailableAudioFormat(compatibleWith: [module], considering: segment.format) else {
            throw CaptureError.unavailable
        }
        let converter = try PCMConverter(from: segment.format, to: format)
        return try await run(module, analyzer: analyzer, update: update) {
            let inputs = segment.buffers.compactMap { buffer -> AnalyzerInput? in
                guard let converted = try converter.convert(buffer) else { return nil }
                return AnalyzerInput(buffer: converted)
            }
            if let end = try await analyzer.analyzeSequence(inputs) {
                try await analyzer.finalizeAndFinish(through: end)
            } else {
                await analyzer.cancelAndFinishNow()
            }
        }
    }

    private static func run(_ module: SpeechTranscriber, analyzer: SpeechAnalyzer,
                            update: @escaping @MainActor (String) -> Void,
                            feed: @escaping @Sendable () async throws -> Void) async throws -> [TranscriptPart] {
        try await withTaskCancellationHandler {
            async let input: Void = feedOrCancel(analyzer, feed)
            var parts: [TranscriptPart] = []
            var display = ""
            for try await result in module.results {
                try Task.checkCancellation()
                let text = String(result.text.characters)
                if result.isFinal {
                    let words = text.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !words.isEmpty {
                        parts.append(TranscriptPart(start: Float(result.range.start.seconds), end: Float(result.range.end.seconds), text: Vocabulary.apply(words)))
                    }
                    display += text
                }
                await update(result.isFinal ? display : display + text)
            }
            try await input
            return parts
        } onCancel: { Task { await analyzer.cancelAndFinishNow() } }
    }

    private static func feedOrCancel(_ analyzer: SpeechAnalyzer, _ feed: @Sendable () async throws -> Void) async throws {
        do { try await feed() }
        catch { await analyzer.cancelAndFinishNow(); throw error }
    }
}

final class PCMConverter: @unchecked Sendable {
    let output: AVAudioFormat
    private let converter: AVAudioConverter?

    init(from input: AVAudioFormat, to output: AVAudioFormat) throws {
        self.output = output
        converter = input == output ? nil : AVAudioConverter(from: input, to: output)
        if input != output && converter == nil { throw CaptureError.start }
        converter?.primeMethod = .none
    }

    // The caller supplies owned buffers in order, from one audio stream.
    func convert(_ buffer: AVAudioPCMBuffer) throws -> AVAudioPCMBuffer? {
        guard let converter else { return buffer }
        let size = ceil(Double(buffer.frameLength) * output.sampleRate / buffer.format.sampleRate) + 1
        guard let result = AVAudioPCMBuffer(pcmFormat: output, frameCapacity: AVAudioFrameCount(size)) else { throw CaptureError.start }
        var offset: AVAudioFrameCount = 0
        var error: NSError?
        let status = converter.convert(to: result, error: &error) { requested, state in
            let count = min(requested, buffer.frameLength - offset)
            guard count > 0 else { state.pointee = .noDataNow; return nil }
            defer { offset += count }
            if count == buffer.frameLength { state.pointee = .haveData; return buffer }
            guard let slice = AVAudioPCMBuffer(pcmFormat: buffer.format, frameCapacity: count) else {
                state.pointee = .noDataNow
                return nil
            }
            slice.frameLength = count
            let stride = Int(buffer.format.streamDescription.pointee.mBytesPerFrame)
            let source = UnsafeMutableAudioBufferListPointer(buffer.mutableAudioBufferList)
            let target = UnsafeMutableAudioBufferListPointer(slice.mutableAudioBufferList)
            for channel in source.indices {
                if let src = source[channel].mData, let dst = target[channel].mData {
                    dst.copyMemory(from: src.advanced(by: Int(offset) * stride), byteCount: Int(count) * stride)
                }
            }
            state.pointee = .haveData
            return slice
        }
        if let error { throw error }
        guard status != .error else { throw CaptureError.start }
        return result.frameLength > 0 ? result : nil
    }
}
