import Foundation

struct RecallBatch: Equatable, Codable, Identifiable {
    let date: Date
    var cards: [Recall]
    var id: Date { date }
}

extension MemoryReport {
    var recallBatch: RecallBatch { RecallBatch(date: date, cards: cards) }
}

struct RecallUndo: Codable {
    let date: Date
    let index: Int
    let before: Recall?
    let after: Recall?
}
