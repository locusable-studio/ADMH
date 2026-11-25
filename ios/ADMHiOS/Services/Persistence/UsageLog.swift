import Foundation
import GRDB
import OSLog

actor UsageLog {
    static let shared = UsageLog()
    private let database: Result<JournalDatabase, Error>

    init(database: Result<JournalDatabase, Error> = JournalDatabase.shared) {
        self.database = database
    }

    func record(_ data: Data?, purpose: String) {
        let object = data.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] }
        let usage = object?["usage"] as? [String: Any]
        let input = usage?["input_tokens"] as? Int ?? 0
        let output = usage?["output_tokens"] as? Int ?? 0
        let entry = UsageEntry(date: .now, purpose: purpose, input: input, output: output,
                               cached: (usage?["input_tokens_details"] as? [String: Int])?["cached_tokens"] ?? 0,
                               reasoning: (usage?["output_tokens_details"] as? [String: Int])?["reasoning_tokens"] ?? 0,
                               total: usage?["total_tokens"] as? Int ?? (input + output),
                               incomplete: usage?["total_tokens"] as? Int == nil && (usage?["input_tokens"] as? Int == nil || usage?["output_tokens"] as? Int == nil))
        do {
            try database.get().queue.write { db in
                try db.execute(sql: "INSERT INTO usage(date,purpose,input,output,cached,reasoning,total,incomplete) VALUES (?,?,?,?,?,?,?,?)",
                    arguments: [entry.date.timeIntervalSinceReferenceDate, purpose, input, output, entry.cached, entry.reasoning, entry.total, entry.incomplete])
            }
        } catch {
            Logger().error("Could not persist model usage: \(error.localizedDescription)")
        }
    }

    func entries(in interval: DateInterval?) throws -> [UsageEntry] {
        try database.get().queue.read { db in
            let rows: [Row]
            if let interval {
                rows = try Row.fetchAll(db, sql: "SELECT * FROM usage WHERE date >= ? AND date < ? ORDER BY date",
                    arguments: [interval.start.timeIntervalSinceReferenceDate, interval.end.timeIntervalSinceReferenceDate])
            } else {
                rows = try Row.fetchAll(db, sql: "SELECT * FROM usage ORDER BY date")
            }
            return rows.map { row in
                UsageEntry(date: Date(timeIntervalSinceReferenceDate: row["date"]), purpose: row["purpose"],
                    input: row["input"], output: row["output"], cached: row["cached"], reasoning: row["reasoning"], total: row["total"], incomplete: row["incomplete"])
            }
        }
    }
}
