import AVFoundation

struct AudioSegment: @unchecked Sendable {
    let url: URL
    let format: AVAudioFormat
    let buffers: AsyncThrowingStream<AVAudioPCMBuffer, Error>
}

// Keep the audio engine running across file boundaries. The CAF is also the
// recovery source if recognition is interrupted or falls behind the microphone.
final class SpeechMicrophone: @unchecked Sendable {
    let segments: AsyncThrowingStream<AudioSegment, Error>
    private let output: AsyncThrowingStream<AudioSegment, Error>.Continuation
    private let engine = AVAudioEngine()
    private let lock = NSLock()
    private let nextURL: @Sendable () -> URL
    private let segmentSeconds: Double?
    private var writer: AVAudioFile?
    private var buffers: AsyncThrowingStream<AVAudioPCMBuffer, Error>.Continuation?
    private var quietFrames = 0
    private var stopped = false

    func isWriting(_ url: URL) -> Bool {
        lock.withLock { writer?.url.lastPathComponent == url.lastPathComponent }
    }
    private var tapped = false

    init(segmentSeconds: Double? = nil, nextURL: @escaping @Sendable () -> URL) {
        (segments, output) = AsyncThrowingStream.makeStream()
        self.nextURL = nextURL
        self.segmentSeconds = segmentSeconds
    }

    func start() throws {
        let input = engine.inputNode
        let source = input.outputFormat(forBus: 0)
        guard source.sampleRate > 0, source.channelCount > 0,
              let mono = AVAudioFormat(standardFormatWithSampleRate: 16_000, channels: 1) else { throw CaptureError.start }
        let converter = try PCMConverter(from: source, to: mono)
        input.installTap(onBus: 0, bufferSize: 2048, format: source) { [weak self] buffer, _ in
            self?.receive(buffer, converter: converter)
        }
        tapped = true
        do { try engine.start() } catch { stop(); throw error }
    }

    func receive(_ input: AVAudioPCMBuffer, converter: PCMConverter) {
        lock.lock()
        defer { lock.unlock() }
        guard !stopped else { return }
        do {
            guard let buffer = try converter.convert(input) else { return }
            if writer == nil {
                let url = nextURL()
                writer = try AVAudioFile(forWriting: url, settings: converter.output.settings)
                let (stream, continuation) = AsyncThrowingStream<AVAudioPCMBuffer, Error>.makeStream(bufferingPolicy: .bufferingOldest(240))
                buffers = continuation
                output.yield(AudioSegment(url: url, format: converter.output, buffers: stream))
            }
            guard let writer else { throw CaptureError.start }
            try writer.write(from: buffer)
            // A tap can reuse its buffer. Give the analyzer an owned copy when no
            // conversion was necessary (converted buffers are already owned).
            var owned = buffer
            if buffer === input {
                guard let copy = AVAudioPCMBuffer(pcmFormat: buffer.format, frameCapacity: buffer.frameLength),
                      let src = buffer.floatChannelData, let dst = copy.floatChannelData else { throw CaptureError.start }
                copy.frameLength = buffer.frameLength
                dst[0].update(from: src[0], count: Int(buffer.frameLength))
                owned = copy
            }
            if case .dropped = buffers?.yield(owned) {
                buffers?.finish(throwing: CaptureError.start)
                buffers = nil
            }
            if let segmentSeconds, let channel = buffer.floatChannelData?[0] {
                let samples = UnsafeBufferPointer(start: channel, count: Int(buffer.frameLength))
                quietFrames = samples.contains { abs($0) > 0.008 } ? 0 : quietFrames + samples.count
                let rate = converter.output.sampleRate
                let elapsed = Double(writer.length) / rate
                if elapsed >= segmentSeconds || (elapsed >= segmentSeconds * 0.75 && Double(quietFrames) >= rate * 0.8) {
                    self.writer = nil
                    quietFrames = 0
                    buffers?.finish()
                    buffers = nil
                }
            }
        } catch {
            stopped = true
            writer = nil
            buffers?.finish(throwing: error)
            output.finish(throwing: error)
        }
    }

    func stop() {
        engine.stop()
        if tapped { engine.inputNode.removeTap(onBus: 0); tapped = false }
        lock.lock()
        defer { lock.unlock() }
        stopped = true
        writer = nil
        buffers?.finish()
        buffers = nil
        output.finish()
    }
}
