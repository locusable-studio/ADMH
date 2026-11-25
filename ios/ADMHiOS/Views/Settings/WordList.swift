import SwiftUI

private struct WordSelection: Identifiable {
    let id = UUID()
    let original: String?
    let color: MarkColor
}

struct WordList: View {
    let highlighting: Bool
    @State private var query = ""
    @State private var selection: WordSelection?

    private var colors: [String: MarkColor] {
        DisplayVocabulary.shared.highlights
    }
    private var terms: [String] {
        if highlighting { return colors.keys.sorted() }
        return DisplayVocabulary.shared.custom.keys.sorted()
    }

    var body: some View {
        List {
            Section {
                let matches = terms.filter { query.isEmpty || $0.localizedCaseInsensitiveContains(query) }
                if !query.isEmpty && matches.isEmpty { Text("没有匹配的词条").foregroundStyle(.secondary) }
                ForEach(matches, id: \.self) { term in
                    Button { edit(term) } label: {
                        HStack {
                            Text(term).foregroundStyle(highlighting ? colors[term]?.textColor ?? .primary : .primary)
                            Spacer()
                            if let color = highlighting ? colors[term] : nil {
                                Circle().fill(color.color).frame(width: 12, height: 12)
                            }
                            Image(systemName: "chevron.forward").font(.caption.weight(.semibold)).foregroundStyle(.tertiary)
                        }.contentShape(Rectangle())
                    }.foregroundStyle(.primary).accessibilityIdentifier("word-" + term)
                }
            } header: {
                if !terms.isEmpty { Text("已添加（\(terms.count)）") }
            } footer: {
                Text(highlighting ? "选定的词会在对话和原文中以指定颜色标出。" : "添加常被听错的人名或专有名词，帮助纠正转写。")
            }
        }
        .journalPage()
        .searchable(text: $query, prompt: "查找已添加的词条")
        .navigationTitle(highlighting ? "高亮词汇" : "自定义词汇")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button { edit(nil) } label: {
                    Label(highlighting ? "添加高亮词" : "添加自定义词", systemImage: "plus")
                }
            }
        }
        .sheet(item: $selection) { item in
            WordEditor(item: item, highlighting: highlighting) { replacement, color in
                try persist(original: item.original, replacement: replacement, color: color)
            }
        }
    }

    private func edit(_ term: String?) {
        selection = WordSelection(original: term, color: term.flatMap { colors[$0] } ?? .yellow)
    }

    private func persist(original: String?, replacement: String?, color: MarkColor) throws {
        var list = terms.filter { $0 != original }
        if let replacement {
            guard !replacement.isEmpty, !replacement.contains(where: \.isNewline) else {
                throw WordError("请输入一个词。")
            }
            guard !list.contains(where: { $0.caseInsensitiveCompare(replacement) == .orderedSame }) else {
                throw WordError("这个词已经在列表里了。")
            }
            list.append(replacement)
        }
        if highlighting {
            var updated = colors
            if let original { updated.removeValue(forKey: original) }
            if let replacement { updated[replacement] = color }
            try VocabularyPatch(list: "highlight", before: colors.mapValues(\.rawValue), after: updated.mapValues(\.rawValue)).write()
        } else {
            try VocabularyPatch(list: "custom", before: DisplayVocabulary.shared.custom, after: Dictionary(uniqueKeysWithValues: list.map { ($0, "") })).write()
        }
    }
}

private struct WordError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { NSLocalizedString(message, comment: "") }
}

private struct WordEditor: View {
    let item: WordSelection
    let highlighting: Bool
    let save: (String?, MarkColor) throws -> Void
    @Environment(\.dismiss) private var dismiss
    @FocusState private var typing: Bool
    @State private var word: String
    @State private var color: MarkColor
    @State private var error: String?
    @State private var deleting = false
    private var term: String { word.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var changed: Bool { term != (item.original ?? "") || color != item.color }

    init(item: WordSelection, highlighting: Bool, save: @escaping (String?, MarkColor) throws -> Void) {
        self.item = item
        self.highlighting = highlighting
        self.save = save
        _word = State(initialValue: item.original ?? "")
        _color = State(initialValue: item.color)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("词语") {
                    TextField("输入词语", text: $word).focused($typing)
                        .autocorrectionDisabled().textInputAutocapitalization(.never)
                        .submitLabel(.done).onSubmit { typing = false }
                }
                if highlighting {
                    Section("高亮效果") {
                        ScrollView(.horizontal) {
                            HStack(spacing: 0) {
                                ForEach(MarkColor.allCases, id: \.self) { option in
                                    Button {
                                        typing = false
                                        color = option
                                    } label: {
                                        Circle().fill(option.color)
                                            .frame(width: 21, height: 21)
                                            .padding(3)
                                            .overlay {
                                                if color == option { Circle().strokeBorder(.primary, lineWidth: 2) }
                                            }
                                            .frame(width: 44, height: 44)
                                        .contentShape(Rectangle())
                                    }
                                    .foregroundStyle(.primary).buttonStyle(.borderless)
                                    .accessibilityLabel(option.title)
                                    .accessibilityAddTraits(color == option ? .isSelected : [])
                                }
                            }
                        }.scrollIndicators(.hidden)
                        Text(AttributedString(String(localized: "预览  ")) + sample)
                            .accessibilityLabel(Text("预览，\(term.isEmpty ? String(localized: "示例词") : term)，\(color.title)"))
                    }
                }
                if let error { Text(error).foregroundStyle(.red) }
                if let original = item.original {
                    Section {
                        Button("删除词条", role: .destructive) { deleting = true }
                            .alert("删除“\(original)”？", isPresented: $deleting) {
                                Button("删除", role: .destructive) { commit(nil) }
                                Button("取消", role: .cancel) {}
                            }
                    }
                }
            }
            .journalPage()
            .navigationTitle(item.original == nil ? (highlighting ? "添加高亮词" : "添加自定义词") : "编辑词条")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("保存") { commit(term) }.disabled(term.isEmpty || !changed)
                }
            }
            .onChange(of: word) { error = nil }
            .onAppear { typing = item.original == nil }
        }
        .interactiveDismissDisabled(changed)
    }

    private var sample: AttributedString {
        var result = AttributedString(term.isEmpty ? String(localized: "示例词") : term)
        result.foregroundColor = color.textColor
        return result
    }

    private func commit(_ value: String?) {
        do { try save(value, color); dismiss() }
        catch { self.error = error.localizedDescription }
    }
}
