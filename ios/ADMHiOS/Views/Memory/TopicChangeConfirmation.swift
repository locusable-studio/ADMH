import SwiftUI

struct TopicChangeConfirmation: View {
    let change: TopicChange
    let confirm: () -> Void
    let cancel: () -> Void
    var body: some View {
        NavigationStack {
            Form {
                Section("涉及主题") { ForEach(change.before) { Text($0.title) } }
                if let title = change.title { LabeledContent("新标题", value: title) }
                if let summary = change.summary { Section("新摘要") { Text(summary) } }
                if change.dissolve { Text("解散后，原文仍可在“记忆 → 原文”中查看，已保存的回忆卡片保留。") }
                Button(change.dissolve ? "确认解散" : "确认修改", role: change.dissolve ? .destructive : nil, action: confirm)
            }.journalPage().navigationBarTitleDisplayMode(.inline).navigationTitle("确认主题操作").toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消", action: cancel) }
            }
        }.interactiveDismissDisabled()
    }
}
