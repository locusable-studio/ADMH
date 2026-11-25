import CryptoKit
import Foundation

enum ChatCardTool {
    typealias Object = [String:Any]

    static func revision<T: Encodable>(_ value: T) throws -> Int {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return SHA256.hash(data:try encoder.encode(value)).prefix(6).reduce(0) { ($0 << 8) | Int($1) }
    }

    struct Read: Codable {
        let revision: Int
        var ranges: [Range<Int>]
        func covers(_ size: Int) -> Bool {
            var end = 0
            for range in ranges.sorted(by: { $0.lowerBound < $1.lowerBound }) {
                if range.lowerBound > end { break }
                end = max(end,range.upperBound)
            }
            return end >= size
        }
    }

    static func read(_ text: String, id: String, revision: Int, args: Object, reads: inout [String:Read]) throws -> Object {
        let text = text as NSString
        let offset = args["offset"] as? Int ?? 0, limit = args["limit"] as? Int ?? 6000
        guard (0...text.length).contains(offset), (1...12000).contains(limit) else { throw OrganizationFailure.invalid }
        let end = min(offset+limit,text.length)
        var read = reads[id].flatMap { $0.revision == revision ? $0 : nil } ?? Read(revision:revision,ranges:[])
        read.ranges.append(offset..<end)
        reads[id] = read
        return ["status":"ok","id":id,"revision":revision,"offset":offset,"next_offset":end,"has_more":end < text.length,"total_characters":text.length,
                "content":text.substring(with:NSRange(location:offset,length:end-offset))]
    }

    static func locate(_ id: String, batches: [RecallBatch]) throws -> (Date,Int,Recall) {
        for batch in batches {
            if let index = batch.cards.firstIndex(where: { $0.recordID?.uuidString.caseInsensitiveCompare(id) == .orderedSame }) {
                return (batch.date,index,batch.cards[index])
            }
        }
        throw OrganizationFailure.invalid
    }

    static func offsetDate(_ text: String) throws -> Date {
        if let date = try? Date(text,strategy:.iso8601) { return date }
        return try Date(text,strategy:Date.ISO8601FormatStyle(includingFractionalSeconds:true))
    }

    static func suggestedTime(_ data: Object, evidence: String, previous: Recall?) throws -> Date? {
        guard let raw = data["due_at"] as? String else { return nil }
        let date = try offsetDate(raw)
        guard date.timeIntervalSince1970 > 0 else { throw OrganizationFailure.invalid }
        if date == (previous?.suggestedReminderAt ?? previous?.reminderAt) { return date }
        let supported: Bool
        if let quotes = data["time_evidence"] as? Object {
            let day = quotes["date"] as? [String] ?? [], time = quotes["time"] as? [String] ?? [], relative = quotes["relative"] as? [String] ?? []
            supported = (!relative.isEmpty || (!day.isEmpty && !time.isEmpty)) && (day + time + relative).allSatisfy { !$0.isEmpty && evidence.contains($0) }
        } else {
            let phrase = (data["time_phrase"] as? String ?? "").trimmingCharacters(in:.whitespacesAndNewlines)
            supported = !phrase.isEmpty && evidence.contains(phrase)
        }
        guard data["time_complete"] as? Bool == true, data["needs_confirmation"] as? Bool == false, supported else { throw OrganizationFailure.invalid }
        return date
    }

    static func changes(_ args: Object, batches: [RecallBatch], memories: [Memory], user: String, reads: [String:Read]) throws -> [MemoryEdit] {
        guard let key = args["key"] as? String, !key.isEmpty, key.utf16.count <= 120,
              let changes = args["changes"] as? [Object], (1...20).contains(changes.count) else { throw OrganizationFailure.invalid }
        var used = Set<String>()
        return try changes.map { change in
            guard let operation = change["operation"] as? String else { throw OrganizationFailure.invalid }
            var coverage: [Bool] = []
            let old: Recall?
            let date: Date, index: Int
            if operation == "create" {
                guard change["revision"] == nil, change["id"] == nil, change["edits"] == nil else { throw OrganizationFailure.invalid }
                old = nil; date = .now; index = 0
            } else {
                guard let id = change["id"] as? String, used.insert(id).inserted else { throw OrganizationFailure.invalid }
                let found = try locate(id,batches:batches)
                guard let read = reads[id], read.revision == (try revision(found.2)), read.revision == change["revision"] as? Int,
                      !read.ranges.isEmpty,
                      (change["content"] == nil && change["structured"] == nil) || read.covers(found.2.detail.utf16.count) else { throw OrganizationFailure.invalid }
                if change["edits"] != nil {
                    coverage = Array(repeating:false,count:found.2.detail.utf16.count)
                    for range in read.ranges {
                        guard range.lowerBound >= 0, range.upperBound <= coverage.count else { throw OrganizationFailure.invalid }
                        for offset in range { coverage[offset] = true }
                    }
                }
                (date,index,old) = found
            }
            var evidence = [user]
            for id in change["sources"] as? [String] ?? [] {
                let source = try locate(id,batches:batches).2
                guard let read = reads[id], read.revision == (try revision(source)), read.covers(source.detail.utf16.count) else { throw OrganizationFailure.invalid }
                evidence.append(source.detail)
            }
            for id in change["memory_sources"] as? [String] ?? [] {
                guard let source = memories.first(where: { $0.id.uuidString == id }).flatMap(MemoryDisplayFilter.evidence),
                      reads["memory:"+id]?.covers(source.transcript.utf16.count) == true else { throw OrganizationFailure.invalid }
                evidence.append(source.transcript)
            }
            if let old { evidence.append(old.detail) }
            var card = old ?? Recall(recordID:UUID(),originalText:evidence.joined(separator:"\n"),title:"",category:"note",detail:"")
            if let sources = change["memory_sources"] as? [String] { card.memorySources = sources.compactMap(UUID.init(uuidString:)) }
            switch operation {
            case "delete": return .card(CardProposal(date:date,index:index,original:old,replacement:nil))
            case "complete", "cancel_reminder", "set_reminder":
                guard Set(change.keys).isSubset(of:["operation","id","revision","reminderTime"]), CardKind(category:card.category) == .todo, operation == "complete" || card.completed != true else { throw OrganizationFailure.invalid }
                if operation == "set_reminder" {
                    guard let value = change["reminderTime"] as? String, let time = try? offsetDate(value), time > .now else { throw OrganizationFailure.invalid }
                    card.reminderAt = time; card.reminderID = card.reminderID ?? UUID()
                } else {
                    card.reminderAt = nil; card.reminderID = nil
                    if operation == "cancel_reminder" { card.suggestedReminderAt = nil }
                    if operation == "complete" { card.completed = true }
                }
            case "edit","create":
                if let title = change["title"] as? String { card.title = title }
                if let tags = change["tags"] as? [String] { card.tags = tags }
                if let content = change["content"] as? String {
                    guard change["edits"] == nil else { throw OrganizationFailure.invalid }; card.detail = content
                } else if let edits = change["edits"] as? [[String:String]] {
                    guard (1...20).contains(edits.count) else { throw OrganizationFailure.invalid }
                    for edit in edits {
                        guard let before = edit["before"], !before.isEmpty, let after = edit["after"],
                              card.detail.components(separatedBy:before).count == 2, let range = card.detail.range(of:before) else { throw OrganizationFailure.invalid }
                        let ns = NSRange(range,in:card.detail)
                        let span = ns.location..<(ns.location + ns.length)
                        guard coverage[span].allSatisfy({ $0 }) else { throw OrganizationFailure.invalid }
                        coverage.replaceSubrange(span,with:repeatElement(true,count:after.utf16.count))
                        card.detail.replaceSubrange(range,with:after)
                    }
                }
                if let structured = change["structured"] as? Object {
                    guard let name = structured["category"] as? String, let kind = CardKind(rawValue:name), kind != .note,
                          let data = structured["data"] as? Object, old == nil || change["content"] != nil || change["edits"] != nil else { throw OrganizationFailure.invalid }
                    card.category = name
                    let proof = evidence.joined(separator:"\n")
                    switch kind {
                    case .item:
                        let items = try AndroidMemoryTask.decode([ItemLocation].self,data["items"] ?? [])
                        guard !items.isEmpty, items.allSatisfy({ $0.matches(proof) }) else { throw OrganizationFailure.invalid }
                        card.locations = items
                        if card.detail.isEmpty { card.detail = items.map { $0.name + " " + $0.location }.joined(separator:"\n") }
                    case .measurement:
                        let entry = try AndroidMemoryTask.decode(MeasurementEntry.self,data["entry"] ?? [:])
                        guard entry.matches(proof) else { throw OrganizationFailure.invalid }
                        card.measurement = entry
                        if card.detail.isEmpty { card.detail = entry.metric + " " + entry.value + entry.unit }
                    case .ledger:
                        guard var raw = data["entry"] as? Object else { throw OrganizationFailure.invalid }
                        raw["amountText"] = raw["amount_text"]
                        let entry = try AndroidMemoryTask.decode(LedgerEntry.self,raw)
                        guard entry.matches(proof) else { throw OrganizationFailure.invalid }
                        card.ledger = entry
                        if card.detail.isEmpty { card.detail = entry.formatted }
                    case .todo:
                        if card.detail.isEmpty { card.detail = data["content"] as? String ?? "" }
                        card.suggestedReminderAt = try suggestedTime(data, evidence: proof, previous: old)
                    case .note: break
                    }
                } else if let old, ![CardKind.note,.todo].contains(CardKind(category:old.category)), change["content"] != nil || change["edits"] != nil { throw OrganizationFailure.invalid }
                guard !card.detail.contains("�") || old?.detail.contains("�") == true, !card.detail.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty, card.detail.utf16.count <= 100000 else { throw OrganizationFailure.invalid }
                if card.title.isEmpty { card.title = String(card.detail.prefix(80)) }
            default: throw OrganizationFailure.invalid
            }
            return .card(CardProposal(date:date,index:index,original:old,replacement:card))
        }
    }
}
