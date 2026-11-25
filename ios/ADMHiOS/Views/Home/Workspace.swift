import SwiftUI

enum WorkspacePage: String, Identifiable {
    case memory = "记忆", recall = "回忆", settings = "设置", model = "模型服务", preference = "用户偏好"
    var id: Self { self }
    var symbol: String {
        switch self {
        case .memory: "clock.arrow.circlepath"
        case .recall: "rectangle.stack"
        case .settings: "gearshape"
        case .model: "network"
        case .preference: "slider.horizontal.3"
        }
    }
}

struct Workspace<Chat: View, Detail: View>: View {
    @State private var collection: WorkspacePage = .memory
    @State private var reading = false
    @State private var utility: WorkspacePage?
    @ViewBuilder let chat: (@escaping (WorkspacePage) -> Void) -> Chat
    @ViewBuilder let detail: (WorkspacePage) -> Detail

    var body: some View {
        NavigationStack {
            chat(open).frame(maxWidth: 720)
                .navigationTitle("ADMH")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    group([.memory, .recall], placement: .topBarLeading)
                    group([.preference, .settings], placement: .topBarTrailing)
                }
        }
        .fullScreenCover(isPresented: $reading) {
            NavigationStack {
                detail(collection)
                    .journalReadingWidth()
                    .navigationTitle(LocalizedStringKey(collection.rawValue))
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("关闭", systemImage: "xmark") { reading = false }
                        }
                    }
            }
        }
        .sheet(item: $utility) { page in
            NavigationStack {
                detail(page).navigationTitle(LocalizedStringKey(page.rawValue))
                    .toolbar {
                        if page != .preference {
                            ToolbarItem(placement: .cancellationAction) {
                                Button("关闭", systemImage: "xmark") { utility = nil }
                            }
                        }
                    }
            }
            .presentationSizing(.form)
        }
        .onOpenURL { url in
            guard url.scheme == "admh" else { return }
            if url.host == "memory" { open(.memory) }
            if url.host == "recall" { open(.recall) }
        }
    }

    @ToolbarContentBuilder private func group(_ pages: [WorkspacePage], placement: ToolbarItemPlacement) -> some ToolbarContent {
        ToolbarItemGroup(placement: placement) {
            ForEach(pages) { button($0) }
        }
    }

    private func button(_ page: WorkspacePage) -> some View {
        Button(LocalizedStringKey(page.rawValue), systemImage: page.symbol) { open(page) }
            .labelStyle(.iconOnly)
    }

    private func open(_ page: WorkspacePage) {
        if page == .memory || page == .recall {
            utility = nil
            collection = page
            reading = true
        } else { utility = page }
    }
}
