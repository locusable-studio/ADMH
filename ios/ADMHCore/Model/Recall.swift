import Foundation

struct Recall: Equatable, Codable, Identifiable {
    var recordID: UUID?
    var tags: [String]?
    var originalText: String?
    var memorySources: [UUID]?
    var automaticallyUpdatedAt: Date?
    var ledger: LedgerEntry?
    var measurement: MeasurementEntry?
    var locations: [ItemLocation]?
    var archived: Bool?
    var suggestedReminderAt: Date?
    var reminderAt: Date?
    var reminderID: UUID?
    var completed: Bool?
    var title: String
    var category: String
    var detail: String
    var id: String { "\(category)\u{1f}\(title)\u{1f}\(detail)" }
}

struct MemoryReport: Equatable, Codable, Identifiable {
    var dissolved: Bool?
    var continuesPrevious: Bool?
    var draftCursor: UUID?
    var draftTitle: String?
    var draftSummary: String?
    var date: Date
    var sourceIDs: [UUID]
    var title: String
    var summary: String
    var cards: [Recall]
    var id: Date { date }
}


struct SpeakerInterval: Codable {
    let start: Float
    let end: Float
    let cluster: Int
    let isSelf: Bool
    var score: Float?
}
