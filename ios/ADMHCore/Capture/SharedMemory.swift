import Foundation

enum SharedMemory {
    static let group = "group.com.locusable.admh"
    static let control = "com.locusable.admh.capture"
    static let status = "com.locusable.admh.status"
    static let topics = "com.locusable.admh.topics"
    static let recalls = "com.locusable.admh.recalls"

    static var defaults: UserDefaults? { UserDefaults(suiteName: group) }

    static var isRecording: Bool {
        guard let updated = defaults?.object(forKey: "captureHeartbeat") as? Date else { return false }
        return Date().timeIntervalSince(updated) < 25
    }

    static func publishCapture(_ recording: Bool) {
        defaults?.set(recording ? Date() : nil, forKey: "captureHeartbeat")
    }


}
