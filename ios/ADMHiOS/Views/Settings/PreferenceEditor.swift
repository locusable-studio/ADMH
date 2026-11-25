import SwiftUI

struct PreferenceEditor: View {
    @Binding var preference: String
    @Environment(\.dismiss) private var dismiss
    @State private var original: String
    @State private var draft: String
    @State private var conflict = false

    init(preference: Binding<String>) {
        _preference = preference
        _original = State(initialValue: preference.wrappedValue)
        _draft = State(initialValue: preference.wrappedValue)
    }

    var body: some View {
        Form {
            Section {
                TextEditor(text: $draft)
                    .frame(minHeight: 132)
                    .overlay(alignment: .topLeading) {
                        if draft.isEmpty { Text("写下你希望助手如何回答问题、整理记忆。").foregroundStyle(.secondary).padding(.leading, 5).padding(.top, 8).allowsHitTesting(false).accessibilityHidden(true) }
                    }
                    .accessibilityLabel("用户偏好")
            } header: { Text("对话与整理偏好") } footer: {
                Text("\(draft.unicodeScalars.count) / 500").monospacedDigit()
                    .foregroundStyle(draft.unicodeScalars.count > 500 ? Color.red : .secondary)
                    .frame(maxWidth: .infinity, alignment: .trailing)
            }
            if conflict { Text("用户偏好已更新，请核对后再保存。").foregroundStyle(.red) }
        }
        .journalPage()
        .interactiveDismissDisabled(draft != original)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) { Button("取消", systemImage: "xmark") { dismiss() }.labelStyle(.iconOnly) }
            ToolbarItem(placement: .confirmationAction) {
                Button("保存") {
                    guard preference == original else { original = preference; conflict = true; return }
                    preference = draft
                    dismiss()
                }.disabled(draft == original || draft.unicodeScalars.count > 500)
            }
        }
    }
}
