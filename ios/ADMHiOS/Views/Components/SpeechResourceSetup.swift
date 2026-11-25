import Speech
import SwiftUI

struct SpeechResourceSetup: View {
    let advance: () -> Void
    @State private var request: AssetInstallationRequest?
    @State private var running = false
    @State private var unsupported = false
    @State private var failure: String?
    @State private var attempt = 0

    var body: some View {
        Form {
            Section {
                if let failure {
                    Text(failure).foregroundStyle(.secondary)
                    Button("重试") { attempt += 1 }
                } else if unsupported {
                    Text("当前设备或语言暂不支持系统转写。")
                    Button("下一步", action: advance)
                } else if let request {
                    if running {
                        VStack(alignment: .leading, spacing: 8) {
                            Text("正在下载系统语音资源")
                            ProgressView(request.progress)
                        }
                        .accessibilityElement(children: .combine)
                    } else {
                        Button("下载系统语音资源") { running = true }
                    }
                } else {
                    ActivityStatusLabel("正在检查系统语音资源")
                }
            } footer: {
                if request != nil { Text("由 Apple 提供，用于在设备上转写当前语言。") }
            }
        }
        .journalPage()
        .task(id: attempt) {
            failure = nil
            request = nil
            do {
                let module = try await SystemTranscription.configuredModule()
                let status = await AssetInventory.status(forModules: [module])
                try Task.checkCancellation()
                if status == .unsupported { unsupported = true; return }
                if status == .installed { advance(); return }
                let installation = try await AssetInventory.assetInstallationRequest(supporting: [module])
                try Task.checkCancellation()
                if let installation {
                    request = installation
                    running = status == .downloading
                } else { advance() }
            } catch CaptureError.unavailable {
                if !Task.isCancelled { unsupported = true }
            } catch {
                if !Task.isCancelled { failure = error.localizedDescription }
            }
        }
        .task(id: running) {
            guard running, let request else { return }
            do {
                try await request.downloadAndInstall()
                try Task.checkCancellation()
                advance()
            } catch {
                if !Task.isCancelled { running = false; failure = error.localizedDescription }
            }
        }
    }
}
