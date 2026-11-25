import AVFoundation
import Foundation
import Speech

@MainActor enum VoiceRecovery {
    static let draftKey = "conversationComposerDraft"
    static let root = URL.applicationSupportDirectory.appending(path:"ADMH/voice-drafts")
    static var active: UUID?
    private static var recoveryTimer: Task<Void,Never>?
    private static var work: Task<Bool,Never>?

    struct Metadata: Codable {
        var base: String
        var draft: String
    }

    static func begin(_ base: String) throws -> (UUID,URL) {
        let id = UUID()
        let dir = root.appending(path:id.uuidString)
        try FileManager.default.createDirectory(at:dir,withIntermediateDirectories:true)
        try store(Metadata(base:base,draft:base),in:dir)
        active = id
        Recovery.scheduleVoiceRecovery()
        return (id,dir.appending(path:"audio.caf"))
    }

    static func store(_ info: Metadata, in dir: URL) throws {
        try JournalDatabase.shared.get().set(JSONEncoder().encode(info), for: "voiceDraft." + dir.lastPathComponent)
    }

    static func release(_ id: UUID, complete: Bool) {
        if active == id { active = nil }
        if complete { try? finish(root.appending(path: id.uuidString)) }
        else {
            Recovery.scheduleVoiceRecovery()
            recoveryTimer?.cancel()
            recoveryTimer = Task {
                do { try await Task.sleep(for:.seconds(20)) } catch { return }
                _ = await recover()
            }
        }
    }

    private static func finish(_ directory: URL) throws {
        try JournalDatabase.shared.get().set(nil, for: "voiceDraft." + directory.lastPathComponent)
        try FileManager.default.removeItem(at: directory)
    }

    static func recover() async -> Bool {

        if let work { return await work.value }
        let task = Task { @MainActor in
            defer { work = nil }
            guard FileManager.default.fileExists(atPath:root.path(percentEncoded:false)) else { return true }
            do {
                let dirs = try FileManager.default.contentsOfDirectory(at:root,includingPropertiesForKeys:nil)
                var finished = true
                for dir in dirs {
                    try Task.checkCancellation()
                    if UUID(uuidString:dir.lastPathComponent) == active { finished = false; continue }
                    guard let data = try JournalDatabase.shared.get().data("voiceDraft." + dir.lastPathComponent) else { continue }
                    let info = try JSONDecoder().decode(Metadata.self, from: data)
                    let audio = dir.appending(path:"audio.caf")
                    var text = info.draft
                    if FileManager.default.fileExists(atPath:audio.path(percentEncoded:false)),
                       (try? AVAudioFile(forReading:audio).length) ?? 0 > 0 {
                        let result = try await SystemTranscription.file(audio).map(\.text).joined(separator: " ")
                        if !result.isEmpty { text = String((info.base + Vocabulary.apply(result)).prefix(12000)) }
                    }
                    let current = UserDefaults.standard.string(forKey:draftKey) ?? ""
                    if current == info.base || current == info.draft || current.isEmpty {
                        UserDefaults.standard.set(text,forKey:draftKey)
                    } else if current != text {
                        let recovered = String(text.dropFirst(text.hasPrefix(info.base) ? info.base.count : 0))
                        if !recovered.isEmpty && !current.hasSuffix(recovered) {
                            UserDefaults.standard.set(current + "\n" + recovered,forKey:draftKey)
                        }
                    }
                    try finish(dir)
                }
                return finished
            } catch { return false }
        }
        work = task
        return await task.value
    }

    static func interrupt() {
        work?.cancel()
    }

}
