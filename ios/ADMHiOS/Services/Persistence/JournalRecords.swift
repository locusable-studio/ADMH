import Foundation
import GRDB

extension JournalDatabase {
    private func records<T: Decodable>(_ type: T.Type, _ sql: String, in db: Database) throws -> [T] {
        try Data.fetchAll(db, sql: sql).map { try JSONDecoder().decode(type, from: $0) }
    }

    func transcripts() throws -> [Memory] {
        try queue.read { try records(Memory.self, "SELECT value FROM transcript ORDER BY date DESC, id", in: $0) }
    }

    func transcript(_ id: UUID) throws -> Memory? {
        try queue.read { db in
            try Data.fetchOne(db, sql: "SELECT value FROM transcript WHERE id=?", arguments: [id.uuidString])
                .map { try JSONDecoder().decode(Memory.self, from: $0) }
        }
    }

    func transcripts(in interval: DateInterval) throws -> [Memory] {
        try queue.read { db in
            try Data.fetchAll(db, sql: "SELECT value FROM transcript WHERE date >= ? AND date < ? ORDER BY date DESC, id",
                arguments: [interval.start.timeIntervalSinceReferenceDate, interval.end.timeIntervalSinceReferenceDate])
                .map { try JSONDecoder().decode(Memory.self, from: $0) }
        }
    }

    func transcriptDates() throws -> [Date] {
        try queue.read { db in
            try Double.fetchAll(db, sql: "SELECT date FROM transcript ORDER BY date DESC").map(Date.init(timeIntervalSinceReferenceDate:))
        }
    }

    func save(_ memory: Memory) throws {
        try queue.write { db in
            try db.execute(sql: "INSERT INTO transcript VALUES (?, ?, ?) ON CONFLICT(id) DO UPDATE SET value=excluded.value",
                           arguments: [memory.id.uuidString, memory.date.timeIntervalSinceReferenceDate, try JSONEncoder().encode(memory)])
        }
    }

    func loadLedger() throws -> ChangeLedger {
        try queue.read { db in
            var ledger = ChangeLedger()
            let decoder = JSONDecoder()
            let links = try Row.fetchAll(db, sql: "SELECT topic, source FROM topicSource ORDER BY topic, position")
            let grouped = Dictionary(grouping: links) { (row: Row) -> Double in row["topic"] }
            ledger.reports = try records(MemoryReport.self, "SELECT value FROM topic ORDER BY position", in: db)
            for index in ledger.reports.indices {
                ledger.reports[index].sourceIDs = try (grouped[ledger.reports[index].date.timeIntervalSinceReferenceDate] ?? []).map {
                    guard let id = UUID(uuidString: $0["source"]) else { throw CocoaError(.fileReadCorruptFile) }
                    return id
                }
            }
            ledger.direct = try records(RecallBatch.self, "SELECT value FROM recallBatch ORDER BY position", in: db)
            func cards(_ table: String) throws -> [Double: [Recall]] {
                let rows = try Row.fetchAll(db, sql: "SELECT owner, value FROM " + table + " ORDER BY owner, position")
                var result: [Double: [Recall]] = [:]
                for row in rows {
                    result[row["owner"], default: []].append(try decoder.decode(Recall.self, from: row["value"]))
                }
                return result
            }
            let topicCards = try cards("topicCard")
            for index in ledger.reports.indices {
                ledger.reports[index].cards = topicCards[ledger.reports[index].date.timeIntervalSinceReferenceDate] ?? []
            }
            let directCards = try cards("directCard")
            for index in ledger.direct.indices {
                ledger.direct[index].cards = directCards[ledger.direct[index].date.timeIntervalSinceReferenceDate] ?? []
            }
            ledger.records = try records(ChangeRecord.self, "SELECT value FROM changeRecord ORDER BY position", in: db)
            func identifiers(_ table: String) throws -> Set<UUID> {
                try Set(String.fetchAll(db, sql: "SELECT id FROM " + table).map {
                    guard let id = UUID(uuidString: $0) else { throw CocoaError(.fileReadCorruptFile) }
                    return id
                })
            }
            ledger.receipts = try identifiers("receipt")
            ledger.partitionedSources = try identifiers("partitioned")
            ledger.extractedSources = try identifiers("extracted")
            func state<T: Decodable>(_ key: String, _ type: T.Type) throws -> T? {
                try Data.fetchOne(db, sql: "SELECT value FROM state WHERE key=?", arguments: [key]).map { try decoder.decode(type, from: $0) }
            }
            ledger.deferredTopicTail = try state("deferredTopicTail", [UUID].self)
            return ledger
        }
    }

    private func sync<T: Encodable & Equatable, ID: Hashable & DatabaseValueConvertible>(
        _ table: String, old: [T], new: [T], id: (T) -> ID, db: Database
    ) throws {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        let positions = Dictionary(uniqueKeysWithValues: old.enumerated().map { (id($0.element), $0.offset) })
        let keys = Set(new.map(id))
        for key in positions.keys where !keys.contains(key) {
            try db.execute(sql: "DELETE FROM " + table + " WHERE id=?", arguments: [key])
        }
        for (position, value) in new.enumerated() {
            let key = id(value)
            if let prior = positions[key], prior == position, old[prior] == value { continue }
            let data = try encoder.encode(value)
            try db.execute(sql: "INSERT INTO " + table + " VALUES (?, ?, ?) ON CONFLICT(id) DO UPDATE SET position=excluded.position, value=excluded.value",
                           arguments: [key, position, data])
        }
    }

    func saveLedger(_ next: ChangeLedger, previous: ChangeLedger) throws {
        try queue.write { db in
            func header(_ report: MemoryReport) -> MemoryReport {
                var header = report
                header.sourceIDs = []
                header.cards = []
                return header
            }
            try sync("topic", old: previous.reports.map(header), new: next.reports.map(header), id: { $0.date.timeIntervalSinceReferenceDate }, db: db)
            let oldSources = Dictionary(uniqueKeysWithValues: previous.reports.map { ($0.date, $0.sourceIDs) })
            for report in next.reports where oldSources[report.date] != report.sourceIDs {
                let key = report.date.timeIntervalSinceReferenceDate
                try db.execute(sql: "DELETE FROM topicSource WHERE topic=?", arguments: [key])
                for (position, source) in report.sourceIDs.enumerated() {
                    try db.execute(sql: "INSERT INTO topicSource VALUES (?, ?, ?)", arguments: [key, position, source.uuidString])
                }
            }
            func batchHeader(_ batch: RecallBatch) -> RecallBatch { RecallBatch(date: batch.date, cards: []) }
            try sync("recallBatch", old: previous.direct.map(batchHeader), new: next.direct.map(batchHeader), id: { $0.date.timeIntervalSinceReferenceDate }, db: db)
            func saveCards(_ table: String, old: [RecallBatch], new: [RecallBatch]) throws {
                let prior = Dictionary(uniqueKeysWithValues: old.map { ($0.date, $0.cards) })
                for batch in new {
                    let before = prior[batch.date] ?? []
                    let owner = batch.date.timeIntervalSinceReferenceDate
                    if before.count > batch.cards.count {
                        try db.execute(sql: "DELETE FROM " + table + " WHERE owner=? AND position>=?", arguments: [owner, batch.cards.count])
                    }
                    for (position, card) in batch.cards.enumerated() where position >= before.count || before[position] != card {
                        try db.execute(sql: "INSERT OR REPLACE INTO " + table + " VALUES (?, ?, ?)",
                                       arguments: [owner, position, try JSONEncoder().encode(card)])
                    }
                }
            }
            try saveCards("topicCard", old: previous.reports.map(\.recallBatch), new: next.reports.map(\.recallBatch))
            try saveCards("directCard", old: previous.direct, new: next.direct)
            try sync("changeRecord", old: previous.records, new: next.records, id: { $0.id.uuidString }, db: db)
            func updateIDs(_ table: String, _ old: Set<UUID>, _ new: Set<UUID>) throws {
                for id in old.subtracting(new) { try db.execute(sql: "DELETE FROM " + table + " WHERE id=?", arguments: [id.uuidString]) }
                for id in new.subtracting(old) { try db.execute(sql: "INSERT INTO " + table + " VALUES (?)", arguments: [id.uuidString]) }
            }
            try updateIDs("receipt", previous.receipts, next.receipts)
            try updateIDs("partitioned", previous.partitionedSources, next.partitionedSources)
            try updateIDs("extracted", previous.extractedSources, next.extractedSources)
            let encoder = JSONEncoder()
            for patch in next.vocabularyEdits { try patch.write(in: db) }
            try Self.set(next.deferredTopicTail.map { try encoder.encode($0) }, for: "deferredTopicTail", in: db)
        }
    }

    func reviews() throws -> [DailyReview] {
        try queue.read { try records(DailyReview.self, "SELECT value FROM dailyReview ORDER BY date DESC", in: $0) }
    }

    func save(_ review: DailyReview) throws {
        try queue.write { try $0.execute(sql: "INSERT OR REPLACE INTO dailyReview VALUES (?, ?)", arguments: [review.date.timeIntervalSinceReferenceDate, try JSONEncoder().encode(review)]) }
    }

    func history() throws -> [ModelMessage] {
        try queue.read { try records(ModelMessage.self, "SELECT value FROM message ORDER BY position", in: $0) }
    }

    func appendMessages(_ messages: ArraySlice<ModelMessage>) throws {
        guard !messages.isEmpty else { return }
        try queue.write { db in
            var position = try Int.fetchOne(db, sql: "SELECT max(position) FROM message") ?? -1
            for message in messages {
                position += 1
                try db.execute(sql: "INSERT INTO message VALUES (?, ?, ?) ON CONFLICT(id) DO NOTHING",
                    arguments: [message.id.uuidString, position, try JSONEncoder().encode(message)])
            }
        }
    }
}
