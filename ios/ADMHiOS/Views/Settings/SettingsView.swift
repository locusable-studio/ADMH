import AVFoundation
import Speech
import SwiftUI
import UserNotifications

struct SettingsView: View {
    @Binding var settings: ModelSettings
    @Binding var preference: String
    @Binding var reasoning: Bool
    let saved: () -> Void
    @AppStorage("fullAccess") private var fullAccess = false
    @AppStorage("automaticReminders") private var automaticReminders = false
    @State private var confirmFullAccess = false
    @State private var reminderError: String?
    @AppStorage("appearance") private var appearance = "system"
    @AppStorage("speakerEnabled") private var speakerEnabled = false
    @AppStorage("chatHaptics") private var haptics = true

    var body: some View {
        Form {
            Section {
                destination("外观", symbol: "circle.lefthalf.filled", value: appearance == "dark" ? "深色" : appearance == "light" ? "浅色" : "跟随系统") {
                    Form { Picker("外观", selection: $appearance) {
                        Text("跟随系统").tag("system"); Text("浅色").tag("light"); Text("深色").tag("dark")
                    }.pickerStyle(.inline).labelsHidden().accessibilityLabel("外观") }.journalPage().navigationTitle("外观")
                }
                destination("词汇（Beta）", symbol: "character.book.closed") {
                    List {
                        NavigationLink("自定义词汇") { WordList(highlighting: false) }
                        NavigationLink("高亮词汇") { WordList(highlighting: true) }
                    }.journalPage().navigationTitle("词汇（Beta）")
                }
            }
            Section {
                destination("声纹", symbol: "person.wave.2", value: speakerEnabled ? "已开启" : "已关闭") { SpeakerSettings() }
                destination("模型", symbol: "cpu") {
                    List {
                        NavigationLink("通用 AI 模型") { ModelConfiguration(settings: $settings, saved: saved) }
                        modelLink("声纹模型", model: .speaker) {
                            Form { ModelDownloadCard(download: .shared(.speaker)) }.journalPage().navigationTitle("声纹模型")
                        }
                        modelLink("向量模型", model: .embedding) { EmbeddingModelSettings() }
                    }.journalPage().navigationTitle("模型")
                }
                destination("Token 用量", symbol: "chart.bar") { UsageSettings() }
            }
            Section {
                destination("权限", symbol: "hand.raised") { PermissionsView() }
                destination("关于", symbol: "info.circle") {
                    AboutView()
                }
            }
            Section {
                Toggle("自动提醒", isOn: Binding(get: { automaticReminders }, set: { enabled in
                    if enabled {
                        Task { do { try await Reminders.authorize(); automaticReminders = true } catch { reminderError = error.localizedDescription } }
                    } else { automaticReminders = false }
                }))
                Toggle("短句屏蔽", isOn: .constant(true))
                    .disabled(true)
                Toggle("对话触感反馈", isOn: $haptics)
                Toggle("显示思考过程", isOn: $reasoning)
            }
            Section {
                Toggle("完全访问", isOn: Binding(get: { fullAccess }, set: { value in
                    if value { confirmFullAccess = true } else { fullAccess = false }
                })).tint(.red)
            }

        }
        .formStyle(.grouped)
        .journalPage()
        .alert("开启完全访问？", isPresented: $confirmFullAccess) {
            Button("取消", role: .cancel) {}
            Button("开启完全访问", role: .destructive) { fullAccess = true }
        } message: { Text("对话中的更新、删除等操作将直接执行，无需确认卡片。") }
        .alert("提醒", isPresented: Binding(get: { reminderError != nil }, set: { if !$0 { reminderError = nil } })) {
            Button("好") { reminderError = nil }
        } message: { Text(reminderError ?? "") }
    }
    private func modelLink<Page: View>(_ title: String, model: LocalModel, @ViewBuilder page: () -> Page) -> some View {
        let status: String
        switch LocalModelDownload.shared(model).phase {
        case .ready: status = "已下载"
        case .downloading: status = "下载中"
        case .verifying: status = "校验中"
        case .failed: status = "下载失败"
        case .available: status = "未下载"
        }
        return NavigationLink(destination: page()) {
            LabeledContent(LocalizedStringKey(title)) { Text(LocalizedStringKey(status)) }
        }.accessibilityLabel(Text(LocalizedStringKey(title))).accessibilityValue(Text(LocalizedStringKey(status)))
    }

    private func destination<Page: View>(_ title: String, symbol: String, value: String? = nil, @ViewBuilder page: () -> Page) -> some View {
        NavigationLink(destination: page()) {
            LabeledContent {
                if let value { Text(LocalizedStringKey(value)) }
            } label: {
                Label { Text(LocalizedStringKey(title)) } icon: {
                    Image(systemName: symbol).foregroundStyle(.secondary)
                }
            }
        }
        .accessibilityLabel(Text(LocalizedStringKey(title)))
        .accessibilityValue(Text(LocalizedStringKey(value ?? "")))
    }

}

struct ModelConfiguration: View {
    @Binding var settings: ModelSettings
    let saved: () -> Void
    @State private var verified = false
    var body: some View {
        Form {
            ModelSetupFields(config: $settings, verified: $verified, saved: saved)
        }.journalPage().navigationTitle("通用 AI 模型")
    }
}

struct PermissionsView: View {
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var phase
    @State private var problem: String?
    @State private var mic = ""
    @State private var notifications = ""
    var body: some View {
        Form {
            permission("麦克风", status: mic) { _ = await AVAudioApplication.requestRecordPermission() }
            permission("通知", status: notifications) { _ = try await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) }
            Button("打开系统设置") { if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) } }
        }.journalPage().navigationTitle("权限").task(id: phase) { await refresh() }
        .alert("权限设置", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) { Button("好") {} } message: { Text(problem ?? "") }
    }
    private func permission(_ title: String, status: String, request: @escaping () async throws -> Void) -> some View {
        LabeledContent(LocalizedStringKey(title)) {
            if status == "未请求" {
                Button("允许") {
                    Task { do { try await request(); await refresh() } catch { problem = error.localizedDescription } }
                }.buttonStyle(.bordered).accessibilityLabel(Text("允许\(NSLocalizedString(title, comment: ""))"))
            } else { Text(LocalizedStringKey(status)).foregroundStyle(.secondary) }
        }
    }
    private func refresh() async {
            switch AVAudioApplication.shared.recordPermission { case .granted: mic = "已允许"; case .denied: mic = "已拒绝"; default: mic = "未请求" }
            switch await UNUserNotificationCenter.current().notificationSettings().authorizationStatus {
            case .authorized, .provisional, .ephemeral: notifications = "已允许"
            case .denied: notifications = "已拒绝"
            default: notifications = "未请求"
            }
    }
}
