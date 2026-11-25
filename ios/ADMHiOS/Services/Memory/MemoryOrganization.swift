import Foundation

struct DailyReview: Codable, Identifiable {
    static func latestCutoff(at now: Date, calendar: Calendar = .current) -> Date? {
        guard let today = calendar.date(bySettingHour: 23, minute: 30, second: 0, of: now) else { return nil }
        return today <= now ? today : calendar.date(byAdding: .day, value: -1, to: today)
    }

    struct Highlight: Codable { let text: String; let sources: [UUID] }
    struct Content: Codable {
        let title: String
        let body: String
        let highlights: [Highlight]

        func validate(sources: Set<UUID>) throws {
            func valid(_ value: String, limit: Int) -> Bool {
                !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && value.count <= limit &&
                value.range(of: #"(?<![0-9])(?:[01]?[0-9]|2[0-3])[:：][0-5][0-9](?![0-9])"#, options: .regularExpression) == nil
            }
            guard valid(title, limit: 120), valid(body, limit: 12000),
                  body.range(of: #"(?m)^\s{0,3}#{1,6}(?:\s|$)|^\s*(?:=+|-{2,})\s*$"#, options: .regularExpression) == nil,
                  highlights.count <= 10, highlights.allSatisfy({ valid($0.text, limit: 500) &&
                      (1...120).contains($0.sources.count) && Set($0.sources).isSubset(of: sources)
                  }) else { throw OrganizationFailure.invalid }
        }
    }
    let date: Date
    let sources: Set<UUID>
    let content: Content
    var overviewKey: String? = nil
    var id: Date { date }
}

enum OrganizationFailure: LocalizedError {
    case invalid
    case activityBoundary

    var errorDescription: String? {
        switch self {
        case .invalid: String(localized: "模型返回的记忆内容或原文引用无效，可重新处理。")
        case .activityBoundary: "Provide verbatim evidence at the boundary that the activity changed, or merge the groups"
        }
    }
}

enum MemoryOrganization {
    typealias TaskAgent = AndroidMemoryTask
    typealias Object = TaskAgent.Object

    struct Partition {
        let topics: [MemoryReport]
        let handled: Set<UUID>
    }

    static func batches(_ rows: [Memory]) -> [[Memory]] {
        var batches: [[Memory]] = []
        var batch: [Memory] = []
        var coveredThrough = Date.distantPast
        var characters = 0
        for row in rows.compactMap(MemoryDisplayFilter.evidence).sorted(by: { $0.date < $1.date }) {
            if let prior = batch.last,
               row.date.timeIntervalSince(coveredThrough) >= 900 || batch.count >= 250 ||
               characters + row.transcript.utf16.count > 32000 || !Calendar.current.isDate(prior.date, inSameDayAs: row.date) {
                batches.append(batch)
                batch = []
                characters = 0
                coveredThrough = .distantPast
            }
            batch.append(row)
            characters += row.transcript.utf16.count
            coveredThrough = max(coveredThrough, endedAt(row))
        }
        if !batch.isEmpty { batches.append(batch) }
        return batches
    }

    static func endedAt(_ row: Memory) -> Date {
        row.date.addingTimeInterval(Double(row.parts?.map(\.end).max() ?? 0))
    }

    static func partition(_ input: [Memory], previous: MemoryReport?, history: [Memory], cutoff: Date) async throws -> Partition {
        try await partition(input, previous: previous, history: history, cutoff: cutoff, config: .saved)
    }

    static func partition(_ input: [Memory], previous: MemoryReport?, history: [Memory], cutoff: Date, config: ModelSettings, canDefer: Bool = true, interveningComplete: Bool = true) async throws -> Partition {
        let rows = input.compactMap(MemoryDisplayFilter.evidence)
        guard !rows.isEmpty else { return Partition(topics: [], handled: []) }
        let context = history.filter { previous?.sourceIDs.contains($0.id) == true }.compactMap(MemoryDisplayFilter.evidence).sorted { $0.date < $1.date }
        let previousPayload: Any
        if let previous, let end = context.last {
            previousPayload = ["title":previous.title, "started_at": Int64(previous.date.timeIntervalSince1970 * 1000),
                               "ended_at": TaskAgent.source(end)["ended_at"]!, "representative_sources":context.map(TaskAgent.source)] as Object
        } else { previousPayload = NSNull() }
        let silent = cutoff.timeIntervalSince(rows.map(endedAt).max()!) >= 900
        let intervening = history.filter { row in context.last.map { row.date > $0.date && row.date < rows[0].date } ?? false }
        let payload: Object = ["previous_topic":previousPayload,"new_sources":rows.map(TaskAgent.source),
                               "ends_at_confirmed_silence":silent,"can_defer_tail":canDefer && !silent,
                               "intervening_complete":interveningComplete,"intervening_sources":intervening.compactMap(MemoryDisplayFilter.evidence).map(TaskAgent.source)]
        let quote = TaskAgent.object(["id":TaskAgent.string,"quote":TaskAgent.string])
        let group = TaskAgent.object(["sources":TaskAgent.array(TaskAgent.string),"opening":quote,"response":quote,"activity_boundary":quote,
                                      "title":TaskAgent.string,"continues_previous":["type":"boolean"]])
        return try await TaskAgent.run("partition_topics", schema: TaskAgent.object(["pending_from":TaskAgent.string,"topics":TaskAgent.array(group)]), inputs:[payload], config:config) { args in
            guard let groups = args["topics"] as? [Object], let pending = args["pending_from"] as? String else { throw OrganizationFailure.invalid }
            var result: [MemoryReport] = []
            var cursor = -1
            for object in groups {
                guard let title = object["title"] as? String, !title.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty, title.utf16.count <= 100,
                      let ids = object["sources"] as? [String], !ids.isEmpty,
                      let continues = object["continues_previous"] as? Bool,
                      let opening = object["opening"] as? [String:String], let response = object["response"] as? [String:String],
                      let first = opening["quote"], let second = response["quote"], !first.isEmpty, !second.isEmpty else { throw OrganizationFailure.invalid }
                if cursor >= 0 {
                    guard let boundary = object["activity_boundary"] as? [String: String],
                          let quote = boundary["quote"]?.trimmingCharacters(in: .whitespacesAndNewlines),
                          !quote.isEmpty,
                          let next = rows.firstIndex(where: { $0.id.uuidString == ids[0] }), next > cursor,
                          rows[cursor...next].contains(where: { $0.id.uuidString == boundary["id"] && $0.transcript.contains(quote) })
                    else { throw OrganizationFailure.activityBoundary }
                }
                var selected: [Memory] = []
                for id in ids {
                    guard let i = rows.firstIndex(where: { $0.id.uuidString == id }), i > cursor else { throw OrganizationFailure.invalid }
                    selected.append(rows[i]); cursor = i
                }
                let openingRows = continues ? context : selected
                guard !continues || (result.isEmpty && previous != nil),
                      let left = openingRows.first(where: { $0.id.uuidString == opening["id"] }),
                      let right = selected.first(where: { $0.id.uuidString == response["id"] }),
                      let start = left.transcript.range(of: first), left.date <= right.date,
                      (left.id == right.id ? String(right.transcript[start.upperBound...]) : right.transcript).contains(second) else { throw OrganizationFailure.invalid }
                var end = continues ? context.last?.date : selected.first?.date
                for row in selected {
                    guard let prior = end, row.date.timeIntervalSince(prior) < 900, Calendar.current.isDate(row.date, inSameDayAs:selected[0].date) else { throw OrganizationFailure.invalid }
                    end = max(prior, row.date.addingTimeInterval(Double(row.parts?.map(\.end).max() ?? 0)))
                }
                result.append(MemoryReport(continuesPrevious:continues, date:selected[0].date, sourceIDs:selected.map(\.id),title:title,summary:"",cards:[]))
            }
            var count = rows.count
            if !pending.isEmpty {
                guard canDefer, !silent, let index = rows.firstIndex(where: { $0.id.uuidString == pending }), index > cursor else { throw OrganizationFailure.invalid }
                count = index
            }
            return Partition(topics:result, handled:Set(rows.prefix(count).map(\.id)))
        }
    }

    static func summarize(_ report: MemoryReport, rows: [Memory], config: ModelSettings) async throws -> MemoryReport {
        let selected = rows.filter { report.sourceIDs.contains($0.id) }.compactMap(MemoryDisplayFilter.evidence).sorted { $0.date < $1.date }
        let offset = report.draftCursor.flatMap { cursor in selected.firstIndex { $0.id == cursor } }.map { $0 + 1 } ?? 0
        var batch: [Memory] = []
        var characters = 0
        for row in selected.dropFirst(offset) {
            if !batch.isEmpty && (batch.count >= 250 || characters + row.transcript.utf16.count > 32000) { break }
            batch.append(row)
            characters += row.transcript.utf16.count
        }
        guard let end = batch.last else { throw OrganizationFailure.invalid }
        let final = offset + batch.count == selected.count
        let actions = final ? ["keep", "dissolve"] : ["draft"]
        let sources: [[Any]] = batch.map { row in
            [Int(row.date.timeIntervalSince(report.date)), NSNull(), row.transcript]
        }
        var previous: Any = NSNull()
        if offset > 0, let title = report.draftTitle, let summary = report.draftSummary {
            previous = ["title": title, "summary": summary]
        }
        let schema = TaskAgent.object(["action":["type":"string","enum":actions],"title":TaskAgent.string,"summary":TaskAgent.string])
        let input: Object = ["sources":sources, "last_batch":final, "previous_summary":previous]
        return try await TaskAgent.run("summarize_topic",schema:schema,inputs:[input],config:config) { args in
            var updated = report
            guard let action = args["action"] as? String, actions.contains(action),
                  let rawTitle = args["title"] as? String, let rawSummary = args["summary"] as? String else { throw OrganizationFailure.invalid }
            updated.draftCursor = nil
            updated.draftTitle = nil
            updated.draftSummary = nil
            if action == "dissolve" {
                updated.dissolved = true
                return updated
            }
            let title = rawTitle.trimmingCharacters(in: .whitespacesAndNewlines)
            let summary = rawSummary.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !title.isEmpty, title.utf16.count <= 100, !summary.isEmpty, summary.utf16.count <= 2000 else { throw OrganizationFailure.invalid }
            if final {
                if updated.title.isEmpty { updated.title = title }
                updated.summary = summary
            } else {
                updated.draftTitle = title
                updated.draftSummary = summary
                updated.draftCursor = end.id
            }
            return updated
        }
    }

    struct CardUpdate {
        var date: Date
        var card: Recall
        var original: Recall?
    }

    static func extract(_ input: [Memory], existing: [RecallBatch], history: [Memory], config: ModelSettings) async throws -> [CardUpdate] {
        let rows = input.compactMap(MemoryDisplayFilter.evidence)
        guard let first = rows.first else { return [] }
        let candidates = existing.filter { Calendar.current.isDate($0.date, inSameDayAs:first.date) }.sorted { $0.date > $1.date }.flatMap { batch in
            batch.cards.filter { $0.archived != true && $0.completed != true && $0.recordID != nil && $0.originalText != nil }.map { (batch.date,$0) }
        }.prefix(100)
        var budget = 20000
        var existingRows: [Object] = []
        for (date, card) in candidates {
            var object = try JSONSerialization.jsonObject(with: JSONEncoder().encode(card)) as? Object ?? [:]
            object.removeValue(forKey:"originalText")
            object["id"] = card.recordID?.uuidString
            object["text"] = card.detail
            object["createdAt"] = Int64(date.timeIntervalSince1970 * 1000)
            let size = try TaskAgent.json(object).utf16.count
            if size <= budget { budget -= size; existingRows.append(object) }
        }
        let sources = rows.map(TaskAgent.source)
        let sourceCutoff = rows.map(endedAt).max() ?? .distantPast
        guard let schema = TaskAgent.resources["cardSchema"] as? Object else { throw OrganizationFailure.invalid }
        return try await TaskAgent.run("extract_memories",schema:schema,inputs:[sources,["existing_cards":existingRows]],config:config,
                                       context:["sources":sources,"existing_cards":existingRows],sources:history.compactMap(MemoryDisplayFilter.evidence).filter { endedAt($0) <= sourceCutoff }) { args in
            guard let cards = args["cards"] as? [Object], cards.count <= 30 else { throw OrganizationFailure.invalid }
            var targets = Set<UUID>()
            return try cards.map { object in
                guard let ids = object["sources"] as? [String], (1...120).contains(ids.count),
                      let title = object["title"] as? String, !title.isEmpty, title.utf16.count <= 200,
                      let content = object["content"] as? String, !content.isEmpty, content.utf16.count <= 30000 else { throw OrganizationFailure.invalid }
                let selected = try ids.map { id in guard let row = rows.first(where: { $0.id.uuidString == id }) else { throw OrganizationFailure.invalid }; return row }
                var original: Recall?
                var date = selected[0].date
                if let target = object["target_id"] as? String, !target.isEmpty {
                    guard existingRows.contains(where: { $0["id"] as? String == target }), let id = UUID(uuidString:target),
                          targets.insert(id).inserted, let found = candidates.first(where: { $0.1.recordID == id }) else { throw OrganizationFailure.invalid }
                    date = found.0; original = found.1
                }
                let evidence = ([original?.originalText].compactMap { $0 } + selected.map(\.transcript)).joined(separator:"\n")
                let structured = object["structured"] as? Object
                guard let category = CardKind(rawValue: structured?["category"] as? String ?? "note"),
                      original == nil || CardKind(category:original!.category) == category else { throw OrganizationFailure.invalid }
                let data = structured?["data"] as? Object ?? [:]
                var card = Recall(recordID:original?.recordID ?? UUID(), originalText:evidence, memorySources:selected.map(\.id), automaticallyUpdatedAt:original == nil ? nil : .now, title:title,category:category.rawValue,detail:content)
                switch category {
                case .ledger:
                    guard var entry = data["entry"] as? Object else { throw OrganizationFailure.invalid }
                    entry["amountText"] = entry["amount_text"]
                    let ledger = try TaskAgent.decode(LedgerEntry.self,entry)
                    guard ledger.matches(evidence) else { throw OrganizationFailure.invalid }
                    card.ledger = ledger
                case .item:
                    let items = try TaskAgent.decode([ItemLocation].self,data["items"] ?? [])
                    guard !items.isEmpty, items.allSatisfy({ $0.matches(evidence) }) else { throw OrganizationFailure.invalid }
                    card.locations = items
                case .measurement:
                    let measure = try TaskAgent.decode(MeasurementEntry.self,data["entry"] ?? [:])
                    guard measure.matches(evidence) else { throw OrganizationFailure.invalid }
                    card.measurement = measure
                case .todo:
                    if data["time_complete"] as? Bool == true, let due = data["due_at"] as? String {
                        card.suggestedReminderAt = try ChatCardTool.offsetDate(due)
                    }
                case .note: break
                }
                return CardUpdate(date:date,card:card,original:original)
            }
        }
    }
}
