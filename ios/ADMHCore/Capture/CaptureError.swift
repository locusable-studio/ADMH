import Foundation

enum CaptureError: LocalizedError {
    case openApp, microphone, speech, start, unavailable, enrolling

    var errorDescription: String? {
        switch self {
        case .enrolling: String(localized: "声纹录制期间无法开启全天记忆。")
        case .openApp: String(localized: "请打开 ADMH 操作全天记忆。")
        case .microphone: String(localized: "请在系统设置中允许 ADMH 使用麦克风。")
        case .speech: String(localized: "请在系统设置中允许 ADMH 使用语音识别。")
        case .start: String(localized: "无法启动录音，请检查麦克风后重试。")
        case .unavailable: String(localized: "当前系统语言的设备端语音识别不可用。")
        }
    }
}
