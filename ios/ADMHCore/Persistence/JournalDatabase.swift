import Foundation
import GRDB

final class JournalDatabase: Sendable {
    static let shared = Result {
        guard let directory = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: SharedMemory.group) else {
            throw CocoaError(.fileNoSuchFile)
        }
        return try JournalDatabase(directory: directory)
    }

    let queue: DatabaseQueue

    init(directory: URL) throws {
        let folder = directory.appending(path: "Journal", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        var configuration = Configuration()
        configuration.journalMode = .wal
        configuration.busyMode = .timeout(5)
        queue = try DatabaseQueue(path: folder.appending(path: "journal.sqlite").path, configuration: configuration)
        try queue.write { db in
            try db.execute(sql: """
                CREATE TABLE IF NOT EXISTS vocabulary (list TEXT NOT NULL, term TEXT NOT NULL, color TEXT NOT NULL, PRIMARY KEY(list, term));
                CREATE TABLE IF NOT EXISTS state (key TEXT PRIMARY KEY, value BLOB NOT NULL);
                CREATE TABLE IF NOT EXISTS transcript (id TEXT PRIMARY KEY, date REAL NOT NULL, value BLOB NOT NULL);
                CREATE INDEX IF NOT EXISTS transcript_date ON transcript(date DESC, id);
                CREATE TABLE IF NOT EXISTS usage (id INTEGER PRIMARY KEY, date REAL NOT NULL, purpose TEXT NOT NULL,
                    input INTEGER NOT NULL, output INTEGER NOT NULL, cached INTEGER NOT NULL,
                    reasoning INTEGER NOT NULL, total INTEGER NOT NULL, incomplete INTEGER NOT NULL);
                CREATE INDEX IF NOT EXISTS usage_date ON usage(date);
                CREATE TABLE IF NOT EXISTS topic (id REAL PRIMARY KEY, position INTEGER NOT NULL, value BLOB NOT NULL);
                CREATE TABLE IF NOT EXISTS topicSource (topic REAL NOT NULL REFERENCES topic(id) ON DELETE CASCADE,
                    position INTEGER NOT NULL, source TEXT NOT NULL, PRIMARY KEY(topic, position));
                CREATE INDEX IF NOT EXISTS topicSource_source ON topicSource(source);
                CREATE TABLE IF NOT EXISTS recallBatch (id REAL PRIMARY KEY, position INTEGER NOT NULL, value BLOB NOT NULL);
                CREATE TABLE IF NOT EXISTS topicCard (owner REAL NOT NULL REFERENCES topic(id) ON DELETE CASCADE,
                    position INTEGER NOT NULL, value BLOB NOT NULL, PRIMARY KEY(owner, position));
                CREATE TABLE IF NOT EXISTS directCard (owner REAL NOT NULL REFERENCES recallBatch(id) ON DELETE CASCADE,
                    position INTEGER NOT NULL, value BLOB NOT NULL, PRIMARY KEY(owner, position));
                CREATE TABLE IF NOT EXISTS changeRecord (id TEXT PRIMARY KEY, position INTEGER NOT NULL, value BLOB NOT NULL);
                CREATE TABLE IF NOT EXISTS receipt (id TEXT PRIMARY KEY);
                CREATE TABLE IF NOT EXISTS partitioned (id TEXT PRIMARY KEY);
                CREATE TABLE IF NOT EXISTS extracted (id TEXT PRIMARY KEY);
                CREATE TABLE IF NOT EXISTS dailyReview (date REAL PRIMARY KEY, value BLOB NOT NULL);
                CREATE TABLE IF NOT EXISTS message (id TEXT PRIMARY KEY, position INTEGER NOT NULL, value BLOB NOT NULL);
                CREATE INDEX IF NOT EXISTS message_position ON message(position);
                """)
        }
    }

    func widgetTitles(topics: Bool, on date: Date) throws -> [String] {
        let interval = Calendar.current.dateInterval(of: .day, for: date)!
        let bounds: StatementArguments = [interval.start.timeIntervalSinceReferenceDate, interval.end.timeIntervalSinceReferenceDate]
        return try queue.read { db in
            let decoder = JSONDecoder()
            if topics {
                let cursor = try Data.fetchCursor(db, sql: "SELECT value FROM topic WHERE id >= ? AND id < ? ORDER BY id DESC", arguments: bounds)
                var titles: [String] = []
                while titles.count < 8, let data = try cursor.next() {
                    let topic = try decoder.decode(MemoryReport.self, from: data)
                    if topic.dissolved != true {
                        let title = topic.title.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !title.isEmpty { titles.append(title) }
                    }
                }
                return titles
            }
            let cursor = try Data.fetchCursor(db, sql: """
                SELECT value FROM (
                    SELECT owner, position, value FROM directCard WHERE owner >= ? AND owner < ?
                    UNION ALL
                    SELECT owner, position, value FROM topicCard WHERE owner >= ? AND owner < ?
                ) ORDER BY owner DESC, position
                """, arguments: bounds + bounds)
            var titles: [String] = []
            while titles.count < 8, let data = try cursor.next() {
                let card = try decoder.decode(Recall.self, from: data)
                if card.archived != true {
                    let title = card.title.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !title.isEmpty { titles.append(title) }
                }
            }
            return titles
        }
    }

    func data(_ key: String) throws -> Data? {
        try queue.read { try Data.fetchOne($0, sql: "SELECT value FROM state WHERE key = ?", arguments: [key]) }
    }

    static func set(_ data: Data?, for key: String, in db: Database) throws {
        if let data {
            try db.execute(sql: "INSERT INTO state VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value=excluded.value",
                           arguments: [key, data])
        } else {
            try db.execute(sql: "DELETE FROM state WHERE key=?", arguments: [key])
        }
    }

    func set(_ data: Data?, for key: String) throws {
        try queue.write { try Self.set(data, for: key, in: $0) }
    }
}
