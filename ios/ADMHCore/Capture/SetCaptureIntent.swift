import AppIntents
import Foundation

struct SetCaptureIntent: SetValueIntent, AudioRecordingIntent, LiveActivityIntent {
    static let title: LocalizedStringResource = "设置全天记忆"
    static let supportedModes: IntentModes = .background
    static let authenticationPolicy: IntentAuthenticationPolicy = .requiresAuthentication

    @Parameter(title: "开启")
    var value: Bool

    init() {}

    init(value: Bool) { self.value = value }

    @MainActor
    func perform() async throws -> some IntentResult {
        #if WIDGET_EXTENSION
        try await unavailableInExtension()
        return .result()
        #else
        try await Capture.shared.setRecording(value, fromIntent: true)
        return .result()
        #endif
    }
}

private func unavailableInExtension() async throws { throw CaptureError.openApp }
