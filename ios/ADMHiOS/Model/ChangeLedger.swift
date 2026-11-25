import Foundation

struct TopicPatch: Equatable, Codable {
    let before: MemoryReport
    let after: MemoryReport
}

enum MemoryEdit: Equatable, Codable {
    case card(CardProposal)
    case topic(TopicPatch)
    case vocabulary(VocabularyPatch)

    var title: String {
        switch self {
        case .vocabulary(let p): return p.list == "highlight" ? "高亮词汇" : "自定义词汇"
        case .card(let c): return c.replacement?.title ?? c.original?.title ?? ""
        case .topic(let p): return p.after.title
        }
    }

    var description: String {
        switch self {
        case .card(let c):
            return [c.original.map { "原回忆：" + $0.title + " · " + $0.detail }, c.replacement.map { "变更后：" + $0.title + " · " + $0.detail + ($0.reminderAt.map { " · " + $0.formatted() } ?? "") + ($0.completed == true ? " · 已完成" : "") } ?? "删除回忆"].compactMap { $0 }.joined(separator: "\n")
        case .vocabulary(let p):
            let removed = p.before.keys.filter { p.after[$0] == nil }.sorted()
            return "删除" + title + "：" + removed.joined(separator:"、")
        case .topic(let p): return p.after.dissolved == true ? "解散主题：" + p.before.title : p.before.title + " → " + p.after.title + "\n" + p.after.summary
        }
    }

    var confirmationMessage: String {
        let detail = confirmationDetail
        return [title, detail].filter { !$0.isEmpty }.joined(separator: "\n")
    }

    var confirmationDetail: String {
        var lines: [String] = []
        func change(_ label: String, _ old: String?, _ new: String?, customLabel: Bool = false) {
            guard old != new else { return }
            let name = customLabel ? label : NSLocalizedString(label, comment: "")
            let none = String(localized: "未设置")
            lines.append(String(localized: "\(name)：\(old ?? none) → \(new ?? none)"))
        }
        switch self {
        case .card(let proposal):
            let old = proposal.original, new = proposal.replacement
            if new == nil { return [String(localized: "删除回忆"), old?.detail].compactMap { $0 }.joined(separator: "\n") }
            if old == nil { lines.append(String(localized: "新增\(CardKind(category: new?.category ?? "").title)")) }
            if let old { change("标题", old.title, new?.title) }
            if old == nil, let detail = new?.detail, !detail.isEmpty { lines.append(detail) }
            else { change("内容", old?.detail, new?.detail) }
            if old != nil { change("类型", old.map { CardKind(category: $0.category).title }, new.map { CardKind(category: $0.category).title }) }
            change("标签", old?.tags?.joined(separator: "、"), new?.tags?.joined(separator: "、"))
            let previousTime = old?.reminderAt ?? old?.suggestedReminderAt
            let nextTime = new?.reminderAt ?? new?.suggestedReminderAt
            let format = Date.FormatStyle.dateTime.year().month().day().hour().minute()
            change("提醒时间", previousTime?.formatted(format), nextTime?.formatted(format))
            if previousTime == nextTime && (old?.reminderAt != nil) != (new?.reminderAt != nil) {
                change("通知", old?.reminderAt == nil ? String(localized: "已关闭") : String(localized: "已开启"),
                       new?.reminderAt == nil ? String(localized: "已关闭") : String(localized: "已开启"))
            }
            if (old?.completed == true) != (new?.completed == true) { change("状态", old?.completed == true ? String(localized: "已完成") : String(localized: "未完成"), new?.completed == true ? String(localized: "已完成") : String(localized: "未完成")) }
            change("金额", old?.ledger?.formatted, new?.ledger?.formatted)
            change("关联人", old?.ledger?.people.joined(separator: "、"), new?.ledger?.people.joined(separator: "、"))
            change("物品", old?.ledger?.items.joined(separator: "、"), new?.ledger?.items.joined(separator: "、"))
            change("测量", old?.measurement.map { "\($0.metric) \($0.value) \($0.unit)" }, new?.measurement.map { "\($0.metric) \($0.value) \($0.unit)" })
            change("位置", old?.locations?.map { "\($0.name)：\($0.location)" }.joined(separator: "、"), new?.locations?.map { "\($0.name)：\($0.location)" }.joined(separator: "、"))
        case .topic(let patch):
            change("标题", patch.before.title, patch.after.title)
            change("摘要", patch.before.summary, patch.after.summary)
            if (patch.before.dissolved == true) != (patch.after.dissolved == true) {
                if patch.after.dissolved == true {
                    lines.append(String(localized: "解散主题后，\(patch.before.sourceIDs.count) 条原文将独立显示。"))
                } else { lines.append(String(localized: "恢复主题")) }
            }
        case .vocabulary(let patch):
            for term in Set(patch.before.keys).union(patch.after.keys).sorted() {
                if patch.before[term] == nil { lines.append(String(localized: "添加：\(term)")) }
                else if patch.after[term] == nil { lines.append(String(localized: "移除：\(term)")) }
                else { change(term, patch.before[term], patch.after[term], customLabel: true) }
            }
        }
        return lines.isEmpty ? String(localized: "没有字段变化") : lines.joined(separator: "\n")
    }

    var inverse: Self {
        switch self {
        case .card(let c): return .card(CardProposal(date: c.date, index: c.index, original: c.replacement, replacement: c.original))
        case .vocabulary(let p): return .vocabulary(VocabularyPatch(list:p.list,before:p.after,after:p.before))
        case .topic(let p): return .topic(TopicPatch(before: p.after, after: p.before))
        }
    }
}

struct EditRequest: Codable, Identifiable {
    var id = UUID()
    var turnID: UUID?
    var expiresAt: Date? = Date.now.addingTimeInterval(300)
    let edits: [MemoryEdit]
    var undoIDs: [UUID] = []

    var requiresConfirmation: Bool {
        !undoIDs.isEmpty || edits.contains { edit in
            switch edit {
            case .topic, .vocabulary: return true
            case .card(let patch): return patch.original != nil || patch.replacement == nil
            }
        }
    }
}

struct ChangeRecord: Equatable, Codable, Identifiable {
    var id = UUID()
    var runID: UUID?
    var turnID: UUID?
    var date: Date?
    let edit: MemoryEdit
    var undone = false
}

struct ChangeLedger: Codable {
    var reports: [MemoryReport] = []
    var direct: [RecallBatch] = []
    var records: [ChangeRecord] = []
    var receipts: Set<UUID> = []
    var vocabularyEdits: [VocabularyPatch] = []
    var deferredTopicTail: [UUID]?
    var partitionedSources: Set<UUID> = []
    var extractedSources: Set<UUID> = []

    private func same<T: Encodable>(_ a: T, _ b: T) throws -> Bool {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        return try encoder.encode(a) == encoder.encode(b)
    }

    func applying(_ request: EditRequest) throws -> Self {
        if receipts.contains(request.id) { return self }
        guard request.expiresAt.map({ $0 > .now }) ?? true else { throw ChangeFailure.expired }
        guard !request.edits.isEmpty else { throw OrganizationFailure.invalid }
        var next = self
        if !request.undoIDs.isEmpty {
            guard Set(request.undoIDs).count == request.edits.count, request.undoIDs.count == request.edits.count else { throw OrganizationFailure.invalid }
            for (id, edit) in zip(request.undoIDs, request.edits) {
                guard let i = next.records.firstIndex(where: { $0.id == id && !$0.undone }),
                      try next.records[i].edit.inverse.payload() == edit.payload() else { throw OrganizationFailure.invalid }
                next.records[i].undone = true
            }
        }
        for edit in request.edits {
            try next.apply(edit)
            if request.undoIDs.isEmpty { next.records.append(ChangeRecord(runID: request.id, turnID:request.turnID, date: .now, edit: edit)) }
        }
        next.receipts.insert(request.id)
        return next
    }

    private mutating func apply(_ edit: MemoryEdit) throws {
        switch edit {
        case .vocabulary(let p):
            vocabularyEdits.append(p)
        case .topic(let p):
            guard let i = reports.firstIndex(where: { $0.date == p.before.date }),
                  reports[i].sourceIDs == p.before.sourceIDs, reports[i].title == p.before.title,
                  reports[i].summary == p.before.summary, reports[i].dissolved == p.before.dissolved else { throw OrganizationFailure.invalid }
            reports[i].title = p.after.title
            reports[i].summary = p.after.summary
            reports[i].dissolved = p.after.dissolved
        case .card(let c):
            let report = reports.firstIndex { $0.date == c.date }
            let batch = direct.firstIndex { $0.date == c.date }
            var cards = report.map { reports[$0].cards } ?? batch.map { direct[$0].cards } ?? []
            if let expected = c.original {
                let matches = try cards.indices.filter { try same(cards[$0], expected) }
                guard matches.count == 1, let index = matches.first else { throw OrganizationFailure.invalid }
                if let replacement = c.replacement { cards[index] = replacement } else { cards.remove(at: index) }
            } else if let replacement = c.replacement {
                if let key = replacement.recordID, cards.contains(where: { $0.recordID == key }) { throw OrganizationFailure.invalid }
                cards.insert(replacement, at: min(max(0, c.index), cards.count))
            } else { throw OrganizationFailure.invalid }
            if let report { reports[report].cards = cards }
            else if let batch { direct[batch].cards = cards }
            else { direct.append(RecallBatch(date: c.date, cards: cards)) }
        }
    }
}

private extension MemoryEdit {
    func payload() throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        switch self {
        case .card(let c): return try encoder.encode(RecallUndo(date: c.date, index: c.index, before: c.original, after: c.replacement))
        case .topic(let p): return try encoder.encode(p)
        case .vocabulary(let p): return try encoder.encode(p)
        }
    }
}

enum ChangeFailure: LocalizedError {
    case expired
    var errorDescription: String? { String(localized: "这次操作的五分钟授权已过期，请重新发起。") }
}
