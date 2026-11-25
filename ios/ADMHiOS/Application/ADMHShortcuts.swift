import AppIntents

struct ToggleCaptureShortcut: AudioRecordingIntent, LiveActivityIntent {
    static let title: LocalizedStringResource = "切换全天记忆"
    static let supportedModes: IntentModes = .background
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresAuthentication

    @MainActor
    func perform() async throws -> some IntentResult {
        let capture = Capture.shared
        try await capture.setRecording(nil, fromIntent: true)
        return .result()
    }
}

struct ADMHShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: ToggleCaptureShortcut(), phrases: ["切换\(.applicationName)的全天记忆"], shortTitle: "切换全天记忆", systemImageName: "mic")
    }
}
