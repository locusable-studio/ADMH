import Foundation

struct ConversationQuery {
    let memories: [Memory]
    let reports: [MemoryReport]
    let batches: [RecallBatch]
    let history: [ModelMessage]
    let preference: String
    var changes: [ChangeRecord] = []

    static let names = [
        "memory_overview": "按时段查询原文总数、首末时间和每日数量",
        "read_memory": "按 UUID 读取原文",
        "read_memory_context": "读取指定 UUID 前后的对话",
        "search_topics": "按内容及时间段查询对话主题",
        "read_topic": "按主题 ID 读取摘要及原文引用",
        "search_notes": "查询笔记、待办、物品、收支和测量",
        "read_note": "按卡片 ID 获取详细内容",
        "read_long_term_memory": "获取用户的助手偏好",
        "search_vocabulary": "读取转写纠错词汇",
        "recall_conversation": "查找历史对话"
    ]

    static var tools: [[String: Any]] {
        (AndroidMemoryTask.resources["chatTools"] as? [[String:Any]] ?? []).filter {
            names[$0["name"] as? String ?? ""] != nil
        }
    }

    static func window(_ args: [String:Any], now: Date, current: [String:Int64]?, previous: [String:Int64]?) throws -> [String:Int64] {
        let specified = args["after"] != nil || args["before"] != nil
        let mode = args["time_scope"] as? String ?? (specified ? "explicit" : "current")
        if args["count"] != nil && !["recent_days","recent_weeks"].contains(mode) { throw OrganizationFailure.invalid }
        if specified && mode != "explicit" { throw OrganizationFailure.invalid }
        var calendar = Calendar(identifier:.gregorian)
        calendar.timeZone = .current
        let today = calendar.startOfDay(for:now)
        let mondayOffset = (calendar.component(.weekday, from: today) + 5) % 7
        let end = Int64(now.timeIntervalSince1970 * 1000) + 1
        func start(_ days: Int) -> Int64 {
            Int64(calendar.date(byAdding:.day,value:days,to:today)!.timeIntervalSince1970 * 1000)
        }
        var first: Int64
        var last = end
        switch mode {
        case "current": if let current { return current }; first = start(-1)
        case "default": first = start(-1)
        case "today": first = start(0)
        case "all": first = 0
        case "this_week": first = start(-mondayOffset)
        case "last_week": first = start(-7-mondayOffset); last = start(-mondayOffset)
        case "recent_days","recent_weeks":
            let count = args["count"] as? Int ?? 3
            guard (1...100000).contains(count) else { throw OrganizationFailure.invalid }
            first = max(0,start(1-count*(mode == "recent_weeks" ? 7 : 1)))
        case "inherit": guard let previous else { throw OrganizationFailure.invalid }; return previous
        case "explicit":
            guard let a = args["after"] as? NSNumber, let b = args["before"] as? NSNumber else { throw OrganizationFailure.invalid }
            first = a.int64Value; last = b.int64Value
        default: throw OrganizationFailure.invalid
        }
        guard first >= 0 && last > first else { throw OrganizationFailure.invalid }
        return ["after":first, "before":last]
    }

    typealias Object = [String: Any]

    static func milliseconds(_ date: Date) -> Int64 { Int64((date.timeIntervalSince1970 * 1000).rounded()) }

    static func snippet(_ row: Memory) -> Object {
        var item = AndroidMemoryTask.source(row)
        let text = row.transcript as NSString
        item["text"] = text.substring(to: min(500, text.length))
        item["truncated"] = text.length > 500
        return item
    }

    static func failure(_ message: String) -> Object {
        ["status":"error", "message":message, "instruction":"读取当前状态并修复参数；不要重复已成功的操作，也不要把工具错误当作缺少用户事实。"]
    }

    func execute(_ name: String, _ arguments: Object, search: MemorySearch? = nil) async throws -> String {
        let query = (arguments["query"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let id = arguments["id"] as? String ?? ""
        let offset = arguments["offset"] as? Int ?? 0
        let limit = arguments["limit"] as? Int ?? (name == "search_vocabulary" ? 20 : 10)
        guard query.utf16.count <= 300, (0...100000).contains(offset), (1...100).contains(limit) || name == "read_memory" else { throw OrganizationFailure.invalid }
        func matches(_ date: Date) -> Bool {
            let time = Self.milliseconds(date)
            return time >= (arguments["after"] as? NSNumber)?.int64Value ?? 0 && time < (arguments["before"] as? NSNumber)?.int64Value ?? Int64.max
        }
        func page(_ items: [Object], key: String, size: Int) -> Object {
            let rows = Array(items.dropFirst(offset).prefix(size))
            return ["status":"ok",key:rows,"has_more":items.count > offset + rows.count,"next_offset":offset + rows.count]
        }
        func ranked(_ items: [Object], field: String) async -> [Object] {
            guard !query.isEmpty else { return items }
            let values = items.map { $0[field] as? String ?? "" }
            let semantic = await search?.rank(query, values: values) ?? []
            var seen = Set<Int>()
            return (semantic + values.indices.filter { values[$0].localizedCaseInsensitiveContains(query) }).filter { seen.insert($0).inserted }.map { items[$0] }
        }
        let sorted = memories.compactMap(MemoryDisplayFilter.evidence).sorted { ($0.date,$0.id.uuidString) < ($1.date,$1.id.uuidString) }
        let byID = Dictionary(uniqueKeysWithValues: sorted.map { ($0.id, $0) })
        var result: Object
        switch name {
        case "memory_overview":
            let rows = sorted.filter { matches($0.date) }
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.dateFormat = "yyyy-MM-dd"
            let groups = Dictionary(grouping: rows) { formatter.string(from: $0.date) }
            let days: [Object] = groups.keys.sorted().compactMap { date in
                guard let values = groups[date], let first = values.first, let last = values.last else { return nil }
                return ["date":date,"count":values.count,"first_at":Self.milliseconds(first.date),"last_at":Self.milliseconds(last.date)]
            }
            result = page(days, key: "days", size: 10)
            result["count"] = rows.count
            result["timezone"] = TimeZone.current.identifier
            result["first_at"] = rows.first.map { Self.milliseconds($0.date) } as Any
            result["last_at"] = rows.last.map { Self.milliseconds($0.date) } as Any
            let registered = (try JournalDatabase.shared.get().data("speakerProfile")) != nil
            result["speakers"] = registered ? [["id":"my-voiceprint","name":String(localized:"我"),"is_self":true] as Object] : []
            result["coverage_note"] = "These are saved transcript counts and first/last timestamps, not proof of continuous recording."
        case "read_memory", "read_memory_context":
            guard let uuid = UUID(uuidString: id), let anchor = byID[uuid] else { return try AndroidMemoryTask.json(Self.failure("记忆片段不存在")) }
            if name == "read_memory" { return try AndroidMemoryTask.json(AndroidMemoryTask.source(anchor)) }
            let rows = sorted.filter { $0.sessionID == anchor.sessionID }
            let before = arguments["before"] as? Int ?? 3, after = arguments["after"] as? Int ?? 3
            guard (0...99).contains(before), (0...99).contains(after), before + after <= 99,
                  let i = rows.firstIndex(where: { $0.id == anchor.id }) else { throw OrganizationFailure.invalid }
            result = ["status":"ok","anchor_id":id,"memories":rows[max(0,i-before)..<min(rows.count,i+after+1)].map(Self.snippet),
                      "has_older":i > before,"has_newer":rows.count-i-1 > after]
        case "search_topics", "read_topic":
            var items: [Object] = []
            for report in reports.filter({ $0.dissolved != true }).sorted(by: { $0.date > $1.date }) {
                guard let key = report.sourceIDs.first else { continue }
                let rows = report.sourceIDs.compactMap { byID[$0] }.sorted { $0.date < $1.date }
                let start = rows.first?.date ?? report.date
                let end = rows.last.flatMap { AndroidMemoryTask.source($0)["ended_at"] as? Int64 }
                var item: Object = ["id":key.uuidString,"title":report.title,"summary":report.summary,"revision":try ChatCardTool.revision(report),
                                    "started_at":Self.milliseconds(start),"ended_at":end ?? Self.milliseconds(report.date),
                                    "state":report.summary.isEmpty ? "pending_summary" : "summarized","source_count":report.sourceIDs.count]
                if name == "read_topic", key == UUID(uuidString: id) {
                    item.merge(page(rows.map(Self.snippet), key:"memories", size:limit)) { _, new in new }
                    return try AndroidMemoryTask.json(item)
                }
                let after = (arguments["after"] as? NSNumber)?.int64Value ?? 0
                let before = (arguments["before"] as? NSNumber)?.int64Value ?? .max
                if Self.milliseconds(start) < before && (end ?? Self.milliseconds(report.date)) >= after {
                    item["searchText"] = ([report.title,report.summary] + rows.map(\.transcript)).joined(separator:"\n")
                    items.append(item)
                }
            }
            if name == "read_topic" { return try AndroidMemoryTask.json(Self.failure("主题组不存在")) }
            let hits = await ranked(items, field:"searchText").map { $0.filter { $0.key != "searchText" } }
            result = page(hits, key:"topics", size:limit)
        case "search_notes":
            var items: [Object] = []
            for batch in batches.filter({ matches($0.date) }).sorted(by: { $0.date > $1.date }) {
                for card in batch.cards where card.archived != true {
                    guard let key = card.recordID else { continue }
                    let text = ([card.title,card.detail] + (card.tags ?? [])).joined(separator:"\n")
                    items.append(["id":key.uuidString,"revision":try ChatCardTool.revision(card),"category":CardKind(category:card.category).rawValue,
                                  "archived":false,"title":card.title,"tags":card.tags ?? [],"excerpt":String(text.prefix(600)),"searchText":text,
                                  "created_at":Self.milliseconds(batch.date),
                                  "memory_sources":sourceMetadata(card, rows:byID)].merging(modification(card)) { _,new in new })
                }
            }
            let hits = await ranked(items, field:"searchText").map { $0.filter { $0.key != "searchText" } }
            result = page(hits,key:"notes",size:limit)
            result["retrieval"] = query.isEmpty ? "all_notes" : "hybrid_candidates"
        case "search_vocabulary":
            guard let list = arguments["vocabulary"] as? String, ["custom","highlight"].contains(list), offset <= 500, query.utf16.count <= 64 else { throw OrganizationFailure.invalid }
            let terms = try VocabularyPatch.load(list)
            let items: [Object] = terms.keys.sorted().filter { query.isEmpty || $0.localizedCaseInsensitiveContains(query) }.map { word in
                list == "highlight" ? ["term":word,"color":terms[word]!] : ["term":word]
            }
            result = page(items,key:"terms",size:limit)
            result["vocabulary"] = list
        default: throw OrganizationFailure.invalid
        }
        return try AndroidMemoryTask.json(result)
    }

    static func wireRange(_ window: [String:Int64], basis: String) -> Object {
        guard let start = window["after"], let end = window["before"] else { return [:] }
        return ["after":start,"before":end,"basis":basis,"timezone":TimeZone.current.identifier,
                "start":localTime(start),"end_exclusive":localTime(end)]
    }

    static func localTime(_ time: Int64) -> String {
        Date(timeIntervalSince1970: Double(time)/1000).formatted(Date.ISO8601FormatStyle(includingFractionalSeconds: time % 1000 != 0, timeZone: .current))
    }

    static func annotate(_ value: Object, range: Object) -> Object {
        func visit(_ item: Any) -> Any {
            if let rows = item as? [Any] { return rows.map(visit) }
            guard var row = item as? Object else { return item }
            for (key, child) in row where key != "structured" && key != "query_range" {
                if ["started_at","ended_at","created_at","updated_at","at","first_at","last_at"].contains(key), let time = child as? NSNumber {
                    row[key + "_local"] = localTime(time.int64Value)
                } else { row[key] = visit(child) }
            }
            if let start = ["started_at","created_at","at"].compactMap({ row[$0] as? NSNumber }).first?.int64Value,
               let a = range["after"] as? NSNumber, let b = range["before"] as? NSNumber {
                row["outside_query_range"] = start < a.int64Value || start >= b.int64Value || (row["ended_at"] as? NSNumber)?.int64Value ?? 0 >= b.int64Value
            }
            return row
        }
        var annotated = visit(value) as? Object ?? value
        annotated["query_range"] = range
        return annotated
    }

    func modification(_ card: Recall) -> Object {
        let updated = changes.reversed().first { change in
            guard case .card(let patch) = change.edit else { return false }
            return card.recordID != nil && (patch.replacement ?? patch.original)?.recordID == card.recordID
        }?.date
        let date = updated ?? card.automaticallyUpdatedAt
        return ["updated_at":date.map(Self.milliseconds) as Any,"updated_at_basis":updated != nil ? "last_harness_change" : date != nil ? "automatic_update" : "unknown"]
    }

    static func structured(_ card: Recall) throws -> Any {
        let kind = CardKind(category: card.category)
        var data: Object
        switch kind {
        case .todo:
            let time = card.suggestedReminderAt ?? card.reminderAt
            data = ["content":card.title,"due_at":time.map { localTime(milliseconds($0)) } as Any,"needs_confirmation":time == nil,"time_complete":time != nil]
        case .item: data = ["items":(card.locations ?? []).map { ["name":$0.name,"location":$0.location] }]
        case .measurement:
            guard let entry = card.measurement else { return NSNull() }
            data = ["entry":try JSONSerialization.jsonObject(with: JSONEncoder().encode(entry))]
        case .ledger:
            guard let entry = card.ledger, var fields = try JSONSerialization.jsonObject(with: JSONEncoder().encode(entry)) as? Object else { return NSNull() }
            fields.removeValue(forKey:"amountText")
            fields["amount_text"] = entry.amountText
            data = ["entry":fields]
        case .note: return NSNull()
        }
        return ["category":kind.rawValue,"data":data] as Object
    }

    func sourceMetadata(_ card: Recall, rows: [UUID:Memory]) -> [Object] {
        return (card.memorySources ?? []).compactMap { rows[$0] }.map { AndroidMemoryTask.source($0).filter { ["id","started_at","ended_at"].contains($0.key) } }
    }
}
