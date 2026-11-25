import ActivityKit
import AppIntents
import AVFoundation
import Observation
import OSLog
import Speech
import SwiftUI
import WidgetKit

actor CaptureAudio {
    func activate() async throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.record, mode: .default)
        try session.setActive(true)
    }

    func deactivate() async throws {
        let session = AVAudioSession.sharedInstance()
        try session.setActive(false, options: .notifyOthersOnDeactivation)
    }


}

@MainActor
@Observable
final class Capture: NSObject {
    static let shared = Capture()

    private(set) var recording = false
    private(set) var changing = false
    private(set) var transcriptRevision = 0
    var error: String?
    private var captureSession = UUID()
    private var speakerWork: Task<Void,Never>?
    private var awaitingSpeaker: [UUID: Memory] = [:]
    private var rescanSpeakers = false
    private var speakerDirectory: URL { storage.appending(path:"speaker-jobs",directoryHint:.isDirectory) }
    private let audio = CaptureAudio()
    private var microphone: SpeechMicrophone?
    private var liveWork: Task<Void, Never>?
    private var liveSession: UUID?
    private var retryFiles = Set<URL>()
    private(set) var liveText = ""
    private var heartbeat: Task<Void, Never>?
    private var rescanPending = false
    private var processing: Task<Void, Never>?

    private let storage: URL
    private let database: Result<JournalDatabase, Error>
    private let identify: (URL) async -> [SpeakerInterval]?
    private var pending: URL { storage.appending(path: "pending", directoryHint: .isDirectory) }

    init(storage: URL = URL.applicationSupportDirectory.appending(path: "ADMH", directoryHint: .isDirectory),
         database: Result<JournalDatabase, Error> = JournalDatabase.shared,
         identify: @escaping (URL) async -> [SpeakerInterval]? = { file in
             await SpeakerProfile.identify(file)?.map { SpeakerInterval(start: $0.start, end: $0.end, cluster: $0.cluster, isSelf: $0.isSelf, score:$0.score) }
         }) {
        self.storage = storage
        self.database = database
        self.identify = identify
        super.init()
        do {
            try FileManager.default.createDirectory(at: pending, withIntermediateDirectories: true)
            let jobs = FileManager.default.fileExists(atPath: speakerDirectory.path)
                ? try FileManager.default.contentsOfDirectory(at: speakerDirectory, includingPropertiesForKeys: nil) : []
            let pendingIDs = Set(jobs.compactMap { UUID(uuidString: $0.deletingPathExtension().lastPathComponent) })
            for id in pendingIDs {
                if let row = try database.get().transcript(id), row.speakers == nil { awaitingSpeaker[id] = row }
            }
        } catch {
            self.error = error.localizedDescription
        }
        NotificationCenter.default.addObserver(self, selector: #selector(interrupted), name: AVAudioSession.interruptionNotification, object: nil)
    }

    private var captureTransition: Task<Void, Error>?
    private var transitionID: UUID?

    private var activity: Activity<CaptureActivityAttributes>?

    private var enrollment: (id: UUID, resume: Bool, restoreActivity: Bool)?

    func pauseForEnrollment(_ id: UUID) async throws {
        try await serialize {
            if let existing = self.enrollment {
                guard existing.id == id else { throw CaptureError.enrolling }
                return
            }
            self.enrollment = (id, self.recording, self.activity != nil)
            try await self.applyRecording(false, fromIntent: false)
        }
    }

    func endEnrollment(_ id: UUID) async throws {
        try await serialize {
            guard let enrollment = self.enrollment, enrollment.id == id else { return }
            self.enrollment = nil
            if enrollment.resume {
                try await self.applyRecording(true, fromIntent: enrollment.restoreActivity)
            }
        }
    }

    func setRecording(_ enabled: Bool?, fromIntent: Bool = false) async throws {
        try await serialize {
            if var enrollment = self.enrollment {
                guard enabled == false else { throw CaptureError.enrolling }
                enrollment.resume = false
                self.enrollment = enrollment
                return
            }
            try await self.applyRecording(enabled ?? !self.recording, fromIntent: fromIntent)
        }
    }

    private func serialize(_ action: @escaping @MainActor () async throws -> Void) async throws {
        let previous = captureTransition
        let id = UUID()
        let next = Task { @MainActor in
            if let previous { _ = await previous.result }
            try await action()
        }
        transitionID = id
        captureTransition = next
        defer {
            if transitionID == id { captureTransition = nil; transitionID = nil }
        }
        try await next.value
    }

    private func applyRecording(_ enabled: Bool, fromIntent: Bool) async throws {
        guard enabled != recording else { return }
        changing = true
        defer { changing = false }
        if enabled {
            guard await AVAudioApplication.requestRecordPermission() else { throw CaptureError.microphone }
            _ = try await SystemTranscription.module()

            do {
                if fromIntent {
                    activity = try Activity.request(attributes: CaptureActivityAttributes(started: .now),
                        content: ActivityContent(state: .init(), staleDate: nil))
                }
                try await audio.activate()
                captureSession = UUID()
                try beginCapture()
            } catch {
                endActivity()
                try? await audio.deactivate()
                throw error
            }
            recording = true
            heartbeat = Task {
                while !Task.isCancelled {
                    SharedMemory.publishCapture(true)
                    try? await Task.sleep(for: .seconds(5))
                }
            }
        } else {
            await stop()
        }
        refreshStatus()
        processPending()
    }

    private func beginCapture() throws {
        let session = captureSession
        let directory = pending
        let mic = SpeechMicrophone(segmentSeconds: 60) {
            directory.appending(path: session.uuidString + "_" + UUID().uuidString + ".caf")
        }
        try mic.start()
        microphone = mic
        liveSession = session
        liveWork = Task {
            do {
                for try await segment in mic.segments {
                    if !retryFiles.isEmpty { processPending() }
                    do {
                        let parts = try await SystemTranscription.live(segment) { text in
                            self.liveText = MemoryDisplayFilter.visibleLines(text)
                        }
                        try await process(segment.url, recognized: parts)
                    } catch {
                        retryFiles.insert(segment.url)
                        Logger().error("Live segment queued for retry: \(error.localizedDescription)")
                    }
                    liveText = ""
                    Recovery.schedule()
                }
            } catch {
                self.error = error.localizedDescription
                Task { if self.captureSession == session { try? await self.setRecording(false) } }
            }
        }
        Recovery.schedule()
    }

    private func endActivity() {
        guard let previous = activity else { return }
        activity = nil
        Task { await previous.end(nil, dismissalPolicy: .immediate) }
    }

    private func stop() async {
        endActivity()
        heartbeat?.cancel()
        heartbeat = nil
        recording = false
        microphone?.stop()
        microphone = nil
        await liveWork?.value
        liveWork = nil
        liveSession = nil
        retryFiles.removeAll()
        liveText = ""
        try? await audio.deactivate()
    }

    private func refreshStatus() {
        SharedMemory.publishCapture(recording)
        WidgetCenter.shared.reloadTimelines(ofKind: SharedMemory.status)
        ControlCenter.shared.reloadControls(ofKind: SharedMemory.control)
    }

    @objc private nonisolated func interrupted(_ notification: Notification) {
        guard notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt == AVAudioSession.InterruptionType.began.rawValue else { return }
        Task { @MainActor in
            guard recording || changing else { return }
            try? await setRecording(false)
        }
    }

    private func isPending(_ url: URL) -> Bool {
        guard ["m4a", "caf"].contains(url.pathExtension) else { return false }
        if retryFiles.contains(url) { return microphone?.isWriting(url) != true }
        return liveSession.map { !url.lastPathComponent.hasPrefix($0.uuidString + "_") } ?? true
    }

    func processPending() {
        kickSpeaker()
        rescanPending = true
        guard processing == nil else { return }
        processing = Task {
            defer { processing = nil }
            while rescanPending && !Task.isCancelled {
                rescanPending = false
                do {
                    let files = try FileManager.default.contentsOfDirectory(at: pending, includingPropertiesForKeys: [.creationDateKey])
                    for file in files where isPending(file) {
                        if Task.isCancelled { return }
                        do {
                            try await process(file)
                            retryFiles.remove(file)
                        } catch {
                            let audioError = error as NSError
                            if audioError.code == Int(kAudioFileInvalidFileError),
                               ["com.apple.coreaudio.avfaudio", NSOSStatusErrorDomain].contains(audioError.domain) {
                                let folder = storage.appending(path: "unreadable-audio", directoryHint: .isDirectory)
                                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                                try FileManager.default.moveItem(at: file, to: folder.appending(path: file.lastPathComponent))
                                self.error = String(localized: "有录音片段无法读取，已保留原文件。其他录音将继续转写。")
                            } else { Logger().error("Pending transcription failed: \(error.localizedDescription)") }
                        }
                    }
                } catch {
                    self.error = error.localizedDescription
                }
            }
        }
    }

    func interruptProcessing() {
        speakerWork?.cancel()
        processing?.cancel()
    }

    func recover() async -> Bool {
        processPending()
        await processing?.value
        await speakerWork?.value
        guard let files = try? FileManager.default.contentsOfDirectory(at: pending, includingPropertiesForKeys: nil) else { return false }
        return awaitingSpeaker.isEmpty && !files.contains { isPending($0) }
    }

    private func process(_ file: URL, recognized: [TranscriptPart]? = nil) async throws {
        let names = file.deletingPathExtension().lastPathComponent.split(separator:"_")
        guard let last = names.last, let id = UUID(uuidString:String(last)) else { return }
        let sessionID = names.count == 2 ? UUID(uuidString:String(names[0])) : nil
        if try database.get().transcript(id) != nil {
            try FileManager.default.removeItem(at: file)
            return
        }
        let date = try file.resourceValues(forKeys: [.creationDateKey]).creationDate ?? .now
        let parts: [TranscriptPart]
        if let recognized { parts = recognized }
        else { parts = try await SystemTranscription.file(file) }
        let transcript = parts.map(\.text).joined(separator: "\n")
        try Task.checkCancellation()
        if !transcript.isEmpty {
            let needsSpeaker = UserDefaults.standard.bool(forKey: "speakerEnabled")
            if needsSpeaker {
                try FileManager.default.createDirectory(at:speakerDirectory,withIntermediateDirectories:true)
                let job = speakerDirectory.appending(path:id.uuidString + "." + file.pathExtension)
                if !FileManager.default.fileExists(atPath:job.path(percentEncoded:false)) { try FileManager.default.linkItem(at:file,to:job) }
            }
            let memory = Memory(sessionID:sessionID, parts: parts, id: id, date: date, transcript: transcript)
            try database.get().save(memory)
            if needsSpeaker {
                awaitingSpeaker[id] = memory
                kickSpeaker()
            } else { transcriptRevision += 1 }
        }
        try FileManager.default.removeItem(at: file)
    }

    func history(in interval: DateInterval? = nil) async throws -> [Memory] {
        let db = try database.get()
        let pending = Set(awaitingSpeaker.keys)
        let rows = try await Task.detached {
            if let interval { return try db.transcripts(in: interval) }
            return try db.transcripts()
        }.value
        return rows.filter { !pending.contains($0.id) && awaitingSpeaker[$0.id] == nil }
    }

    func recordedDays() async throws -> Set<Date> {
        let db = try database.get()
        return try await Task.detached {
            Set(try db.transcriptDates().map { Calendar.current.startOfDay(for: $0) })
        }.value
    }

    func kickSpeaker() {
        rescanSpeakers = true
        guard speakerWork == nil, FileManager.default.fileExists(atPath: speakerDirectory.path) else { return }
        speakerWork = Task {
            defer { speakerWork = nil }
            while rescanSpeakers && !Task.isCancelled {
                rescanSpeakers = false
                do {
                    let files = try FileManager.default.contentsOfDirectory(at: speakerDirectory, includingPropertiesForKeys: nil)
                    for file in files {
                        try Task.checkCancellation()
                        guard let id = UUID(uuidString: file.deletingPathExtension().lastPathComponent) else { continue }
                        guard var row = awaitingSpeaker[id] else {
                            if try database.get().transcript(id) != nil { try FileManager.default.removeItem(at: file) }
                            continue
                        }
                        if UserDefaults.standard.bool(forKey: "speakerEnabled") {
                            let turns = await identify(file)
                            try Task.checkCancellation()
                            if UserDefaults.standard.bool(forKey: "speakerEnabled") {
                                guard let turns else { continue }
                                row.speakers = turns
                                try database.get().save(row)
                            }
                        }
                        // Remove the durable job before making an unlabelled row visible.
                        try FileManager.default.removeItem(at: file)
                        awaitingSpeaker.removeValue(forKey: id)
                        transcriptRevision += 1
                    }
                } catch is CancellationError { return }
                catch { self.error = error.localizedDescription }
            }
        }
    }

}
