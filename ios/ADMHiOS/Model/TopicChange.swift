import Foundation

struct TopicChange: Codable, Identifiable {
    var id = UUID()
    let before: [MemoryReport]
    let title: String?
    let summary: String?
    let dissolve: Bool

    @MainActor
    func apply(to queue: OrganizationQueue) throws {
        var updated = queue.reports
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        for expected in before {
            guard let index = updated.firstIndex(where: { $0.date == expected.date }),
                  try encoder.encode(expected) == encoder.encode(updated[index]) else { throw OrganizationFailure.invalid }
            if let title { updated[index].title = title }
            if let summary { updated[index].summary = summary }
            if dissolve { updated[index].dissolved = true }
        }
        try queue.persist(updated)
    }
}
