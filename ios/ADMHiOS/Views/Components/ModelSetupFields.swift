import SwiftUI

struct ModelSetupFields: View {
    @Binding var config: ModelSettings
    @Binding var verified: Bool
    @Environment(\.dynamicTypeSize) private var typeSize
    private enum Field { case model, key }
    @FocusState private var focus: Field?
    @State private var checking = false
    @State private var failure: String?
    var onboarding = false
    let saved: () -> Void
    private let providers = ["https://api.openai.com/v1", "https://api.deepseek.com"]

    var body: some View {
        if onboarding {
            Form {
                Section {
                    provider
                } header: {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("第 5 步，共 5 步")
                        ProgressView(value: 5, total: 5).tint(.secondary).accessibilityHidden(true)
                    }
                } footer: {
                    Text("连接模型服务后，即可生成主题和全天总结。")
                }
                Section("连接信息") {
                    model
                    key
                }
                if let failure { Section { Text(failure).foregroundStyle(.red) } }
                if typeSize.isAccessibilitySize {
                    Section { verifyButton }.listRowBackground(Color.clear).listRowInsets(EdgeInsets())
                }
            }
            .formStyle(.grouped)
            .journalPage()
            .frame(maxWidth: 572)
            .frame(maxWidth: .infinity)
            .safeAreaInset(edge: .bottom) {
                if !typeSize.isAccessibilitySize {
                    verifyButton.pageActionInsets()
                }
            }
        } else {
            provider
            model
            key
            if let failure { Text(failure).foregroundStyle(.red) }
            if verified { Label("已验证", systemImage: "checkmark.circle") }
            else {
                Button(action: verify) {
                    if checking { ActivityStatusLabel("正在验证") }
                    else { Text("验证") }
                }.disabled(unavailable)
            }
        }
    }

    private var verifyButton: some View {
        Button(action: verify) {
            Group {
                if checking { ActivityStatusLabel("正在验证") }
                else { Text("验证并完成设置") }
            }.font(.headline).frame(maxWidth: .infinity)
        }
        .buttonStyle(.glassProminent).controlSize(.large)
        .disabled(unavailable)
    }

    private var unavailable: Bool { checking || (try? config.endpoint()) == nil }

    private var provider: some View {
        Picker("服务商", selection: $config.address) {
            Text("OpenAI").tag(providers[0])
            Text("DeepSeek").tag(providers[1])
            if !providers.contains(config.address) { Text("原服务商").tag(config.address) }
        }.disabled(checking).onChange(of: config.address) { reset() }
    }

    private var model: some View {
        field("模型名称") {
            TextField("输入模型 ID", text: $config.model).focused($focus, equals: .model)
                .submitLabel(.next).onSubmit { focus = .key }
        }.disabled(checking).onChange(of: config.model) { reset() }
            .autocorrectionDisabled().textInputAutocapitalization(.never)
    }

    private var key: some View {
        field("API 密钥") {
            SecureField("输入密钥", text: $config.key).focused($focus, equals: .key)
                .submitLabel(.done).onSubmit { focus = nil }
        }.disabled(checking).onChange(of: config.key) { reset() }
            .autocorrectionDisabled().textInputAutocapitalization(.never)
    }

    @ViewBuilder
    private func field<Content: View>(_ title: LocalizedStringKey, @ViewBuilder content: () -> Content) -> some View {
        if typeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 6) {
                Text(title)
                content().accessibilityLabel(title)
            }
        } else {
            LabeledContent(title) {
                content().multilineTextAlignment(.trailing).accessibilityLabel(title)
            }
        }
    }

    private func reset() { verified = false; failure = nil }

    private func verify() {
        focus = nil
        checking = true
        failure = nil
        let candidate = config
        Task {
            defer { checking = false }
            do {
                _ = try await candidate.response([ModelMessage(role: "user", content: "OK")], instructions: "仅回复 OK。", purpose: "连接测试")
                guard candidate.address == config.address, candidate.model == config.model, candidate.key == config.key else { return }
                try candidate.save()
                verified = true
                saved()
            } catch { failure = error.localizedDescription }
        }
    }
}
