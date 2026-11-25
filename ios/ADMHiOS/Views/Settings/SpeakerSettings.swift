import AVFoundation
import SwiftUI

struct SpeakerSettings: View {
    @AppStorage("speakerEnabled") private var enabled = false
    private var installed: Bool { if case .ready = LocalModelDownload.shared(.speaker).phase { return true }; return false }
    @State private var registered = (try? JournalDatabase.shared.get().data("speakerProfile")) != nil
    private static let passages = ["speaker.reading.1", "speaker.reading.2", "speaker.reading.3"]
    private var minimumSeconds: Int { parts.isEmpty ? 8 : 12 }
    @State private var enrolling = false
    @State private var busy = false
    @State private var recorder: AVAudioRecorder?
    @State private var parts: [[Float]] = []
    @State private var error: String?
    @State private var enrollmentID: UUID?
    @State private var ownsSession = false
    @Environment(\.scenePhase) private var phase

    var body: some View {
        Form {
            Section {
                if !installed {
                    ModelDownloadCard(download: .shared(.speaker))
                } else if registered {
                    Toggle("识别我的声音", isOn: $enabled)
                }
            }
            if installed {
                Section("我的声纹") {
                    if !enrolling {
                        if !registered { Text("录制三段自己的声音，之后可在转写原文里识别哪些话是你说的。").font(.subheadline).foregroundStyle(.secondary) }
                        Button(registered ? "重新录制声纹" : "注册声纹") { parts = []; enrolling = true }
                    } else {
                        Text("第 \(parts.count + 1) / 3 段").font(.subheadline.weight(.semibold)).monospacedDigit()
                        Text("请用平时的语速朗读至少 \(minimumSeconds) 秒，三段均由本人完成。").font(.footnote).foregroundStyle(.secondary)
                        let passage = Self.passages[min(parts.count, Self.passages.count - 1)]
                        VStack(alignment: .leading, spacing: 8) {
                            Text(LocalizedStringKey(passage + ".source")).font(.caption).foregroundStyle(.secondary)
                            Text(LocalizedStringKey(passage)).lineSpacing(4)
                        }.padding(.vertical, 4)
                    }
                }
            }

        }.journalPage().navigationTitle("说话人识别")
        .alert("说话人识别", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button("好") { error = nil }
        } message: { Text(error ?? "") }
        .onChange(of: enabled) { Capture.shared.kickSpeaker() }
        .toolbar {
            if enrolling {
                ToolbarItem(placement: .topBarTrailing) { Button("取消") { reset() } }
            }
        }
        .safeAreaInset(edge: .bottom) {
            if enrolling {
                Button {
                    if recorder == nil { run { try await start() } } else { run { try await finish() } }
                } label: {
                    Group {
                        if busy {
                            ActivityStatusLabel("正在处理录音")
                        } else {
                            Label(recorder == nil ? "开始录音" : "完成这一段", systemImage: recorder == nil ? "mic" : "stop.fill")
                        }
                    }
                        .font(.headline).frame(maxWidth: .infinity)
                }.buttonStyle(.glassProminent).controlSize(.large)
                    .pageActionInsets()
            }
        }
        .disabled(busy)
        .onDisappear { reset() }
        .onChange(of: phase) { _, value in if value == .background { reset() } }
    }

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        busy = true
        error = nil
        Task { @MainActor in
            defer { busy = false }
            do { try await action() } catch {
                releaseCapture()
                self.error = error.localizedDescription
            }
        }
    }

    private func start() async throws {
        guard await AVAudioApplication.requestRecordPermission() else { throw CaptureError.microphone }
        guard enrolling else { return }
        let session = AVAudioSession.sharedInstance()
        let id = enrollmentID ?? UUID()
        enrollmentID = id
        try await Capture.shared.pauseForEnrollment(id)
        guard enrolling, enrollmentID == id else {
            try await Capture.shared.endEnrollment(id)
            return
        }
        do {
            try session.setCategory(.record, mode: .default)
            try session.setActive(true)
            ownsSession = true
            let file = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString + ".caf")
            let recording = try AVAudioRecorder(url: file, settings: [
                AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 16000,
                AVNumberOfChannelsKey: 1, AVLinearPCMBitDepthKey: 16
            ])
            guard recording.record(forDuration: 90) else { throw CaptureError.start }
            recorder = recording
        } catch { releaseSession(); throw error }
    }

    private func finish() async throws {
        guard let recording = recorder else { return }
        recording.stop()
        recorder = nil
        releaseSession()
        let url = recording.url
        defer { try? FileManager.default.removeItem(at: url) }
        let seconds = minimumSeconds
        let vector = try await Task.detached(priority: .userInitiated) {
            let audio = try SpeakerProfile.samples(url)
            let voicedSamples = stride(from: 0, to: audio.count, by: 320).reduce(0) { count, offset in
                let window = audio[offset..<min(audio.count, offset + 320)]
                return count + (window.reduce(Float.zero) { $0 + $1 * $1 } / Float(window.count) > 0.000012 ? window.count : 0)
            }
            guard voicedSamples >= seconds * 16_000, let vector = SpeakerEmbedding.extract(model: SpeakerProfile.model, samples: audio, rate: 16000) else { throw SpeakerFailure.shortSample(seconds) }
            return vector
        }.value
        guard enrolling else { return }
        parts.append(vector)
        if parts.count == 3 {
            defer { parts = [] }
            try SpeakerProfile.register(parts)
            Capture.shared.kickSpeaker()
            registered = true
            enabled = true
            enrolling = false
            releaseCapture()
        }
    }

    private func releaseCapture() {
        guard let id = enrollmentID else { return }
        enrollmentID = nil
        Task {
            do { try await Capture.shared.endEnrollment(id) }
            catch { Capture.shared.error = error.localizedDescription }
        }
    }

    private func releaseSession() {
        if ownsSession && !Capture.shared.recording { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
        ownsSession = false
    }

    private func reset() {
        if let recorder {
            recorder.stop()
            try? FileManager.default.removeItem(at: recorder.url)
        }
        recorder = nil
        releaseSession()
        releaseCapture()
        parts = []
        enrolling = false
    }
}
