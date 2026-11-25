import AVFoundation
import SwiftUI
import UserNotifications

struct SetupFlow: View {
    @AppStorage("memorySetupComplete") private var complete = false
    private enum Step: Int {
        case permissions = 1, speech, embedding, speaker, ai

        var title: LocalizedStringKey {
            switch self {
            case .permissions: "权限"
            case .speech: "系统语音识别"
            case .embedding: "向量模型"
            case .speaker: "声纹模型"
            case .ai: "通用 AI 模型"
            }
        }
    }
    @SceneStorage("onboardingStep") private var step: Step = .permissions
    @Environment(\.scenePhase) private var phase
    @Environment(\.horizontalSizeClass) private var width
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.openURL) private var openURL
    @State private var microphone = AVAudioApplication.shared.recordPermission
    @State private var notifications = UNAuthorizationStatus.notDetermined
    @State private var config = ModelSettings.saved
    @State private var verified = false
    private var localModel: LocalModel? {
        switch step { case .embedding: .embedding; case .speaker: .speaker; default: nil }
    }

    private var ready: Bool {
        if let localModel {
            if case .ready = LocalModelDownload.shared(localModel).phase { return true }
            return false
        }
        return microphone == .granted
    }
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Group {
                if step == .speech {
                    SpeechResourceSetup { step = .embedding }
                } else if step == .ai {
                    ModelSetupFields(config: $config, verified: $verified, onboarding: true, saved: advance)
                } else {
                    Form {
                        Section {
                            if let localModel {
                                ModelDownloadCard(download: .shared(localModel)).id(localModel)
                            } else {
                                permission("麦克风", detail: "用于全天记忆录音", icon: "mic", granted: microphone == .granted) { Task { await requestMic() } }
                                permission("通知", detail: "状态通知与待办提醒", icon: "bell", granted: notifications == .authorized) { Task { await requestNotifications() } }
                            }
                        } header: {
                            VStack(alignment: .leading, spacing: 6) {
                                Text("第 \(step.rawValue) 步，共 5 步")
                                ProgressView(value: Double(step.rawValue), total: 5).accessibilityHidden(true)
                            }
                            .textCase(nil)
                        }
                    }
                    .journalPage()
                }
            }
            .safeAreaInset(edge: .bottom) {
                if step != .ai && step != .speech {
                    VStack(spacing: 6) {
                        if step == .permissions && microphone != .granted {
                            Text("允许使用麦克风后可继续，通知可稍后开启。")
                                .font(.footnote).foregroundStyle(.secondary)
                        }
                        Button(action: advance) {
                            Text("下一步").font(.headline).frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.glassProminent).controlSize(.large).disabled(!ready)
                    }
                    .pageActionInsets()
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .background(Color(uiColor: .systemGroupedBackground))
            .textInputAutocapitalization(.never).autocorrectionDisabled()
            .navigationTitle(step.title)
            .navigationBarTitleDisplayMode(width == .regular ? .inline : .large)
            .toolbar {
                if step != .permissions { ToolbarItem(placement: .topBarLeading) {
                    Button("上一步", systemImage: "chevron.backward") { step = step == .embedding ? .permissions : Step(rawValue: step.rawValue - 1) ?? .permissions }.labelStyle(.iconOnly)
                } }
            }
        }
        .animation(reduceMotion ? nil : .default, value: step)
        .task(id: phase) {
            microphone = AVAudioApplication.shared.recordPermission
            notifications = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
            if microphone != .granted { step = .permissions }
        }
        .alert("设置失败", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) { Button("好") {} } message: { Text(error ?? "") }
    }

    private func permission(_ title: String, detail: String, icon: String, granted: Bool, action: @escaping () -> Void) -> some View {
        HStack(spacing: 12) {
            Image(systemName: icon).font(.title3).foregroundStyle(.tint).frame(width: 28)
            VStack(alignment: .leading, spacing: 3) {
                Text(LocalizedStringKey(title)).font(.headline)
                Text(LocalizedStringKey(detail)).font(.footnote).foregroundStyle(.secondary)
            }
            Spacer()
            if granted { Image(systemName: "checkmark.circle.fill").foregroundStyle(.tint).accessibilityLabel("已允许") }
            else { Button("允许", action: action).buttonStyle(.bordered).accessibilityLabel(Text("允许\(NSLocalizedString(title, comment: ""))")) }
        }
    }

    private func requestMic() async {
        if microphone == .denied { systemSettings(); return }
        _ = await AVAudioApplication.requestRecordPermission()
        microphone = AVAudioApplication.shared.recordPermission
    }

    private func requestNotifications() async {
        if notifications == .denied { systemSettings(); return }
        do { _ = try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])
            notifications = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
        } catch { self.error = error.localizedDescription }
    }

    private func systemSettings() {
        if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
    }

    private func advance() {
        guard microphone == .granted else { step = .permissions; return }
        if let next = Step(rawValue: step.rawValue + 1) {
            if ready { step = next }
            return
        }
        guard verified else { return }
        Recovery.scheduleOrganization()
        complete = true
    }
}
