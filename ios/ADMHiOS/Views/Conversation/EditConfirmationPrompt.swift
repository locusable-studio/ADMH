import SwiftUI

struct EditConfirmationPrompt: View {
    let plan: EditRequest
    let confirm: () throws -> Void
    let cancel: () throws -> Void
    @State private var presented = false
    @State private var attempt = 0
    @State private var failure: String?

    var body: some View {
        Color.clear
            .alert(plan.undoIDs.isEmpty ? "确认变更" : "确认撤销", isPresented: $presented) {
                Button("取消", role: .cancel) { perform(cancel) }
                Button("确认执行") { perform(confirm) }
            } message: {
                Text(verbatim: ([failure].compactMap { $0 } + plan.edits.map(\.confirmationMessage)).joined(separator: "\n\n"))
            }
            .task(id: attempt) { presented = true }
    }

    private func perform(_ action: () throws -> Void) {
        do { try action() }
        catch {
            failure = error.localizedDescription
            attempt += 1
        }
    }
}
