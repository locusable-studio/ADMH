import CryptoKit
import Foundation
import Observation
import WidgetKit

@MainActor @Observable
final class OrganizationQueue {
    static let shared = OrganizationQueue()
    private(set) var ledger = ChangeLedger()
    var reports: [MemoryReport] { ledger.reports }
    private let database: Result<JournalDatabase, Error>
    private(set) var reviews: [DailyReview] = []
    private var storageError: Error?
    private var work: Task<Void, Error>?
    private var requested = false
    init(database: Result<JournalDatabase, Error> = JournalDatabase.shared) {
        self.database = database
        do {
            let store = try database.get()
            ledger = try store.loadLedger()
            reviews = try store.reviews()
        } catch { storageError = error }
    }

    func persist(_ updated: [MemoryReport]) throws {
        var next = ledger
        next.reports = updated
        try store(next)
    }

    func commit(_ request: EditRequest) throws {
        try store(ledger.applying(request))
    }

    private func store(_ next: ChangeLedger) throws {
        if let storageError { throw storageError }
        let database = try database.get()
        try database.saveLedger(next, previous: ledger)
        ledger = next
        ledger.vocabularyEdits.removeAll()
        if !next.vocabularyEdits.isEmpty { NotificationCenter.default.post(name: .vocabularyChanged, object: nil) }
        WidgetCenter.shared.reloadTimelines(ofKind: SharedMemory.topics)
        WidgetCenter.shared.reloadTimelines(ofKind: SharedMemory.recalls)
    }

    func cancel() { work?.cancel() }

    func process() async throws {
        if let storageError { throw storageError }
        requested = true
        if let work { return try await work.value }
        let next = Task { @MainActor in
            defer { work = nil }
            while requested {
                requested = false
                try Task.checkCancellation()
                try await run()
            }
        }
        work = next
        try await next.value
    }

    private func validate(_ config: ModelSettings) throws {
        try Task.checkCancellation()
        let saved = ModelSettings.saved
        guard saved.key == config.key, saved.address == config.address, saved.model == config.model else { throw CancellationError() }
    }

    private func run() async throws {
        let config = ModelSettings.saved
        guard (try? config.endpoint()) != nil, Recovery.nextOrganizationDate() <= .now else { return }
        let raw = try await Capture.shared.history()
        let history = raw.compactMap(MemoryDisplayFilter.evidence).sorted { $0.date < $1.date }
        let byID = Dictionary(uniqueKeysWithValues: raw.map { ($0.id, $0) })
        var filtered = ledger
        var needsWrite = false
        for i in filtered.reports.indices {
            let report = filtered.reports[i]
            if report.dissolved != true && !report.sourceIDs.isEmpty && report.sourceIDs.allSatisfy({ id in
                guard let raw = byID[id] else { return false }
                return MemoryDisplayFilter.evidence(raw) == nil
            }) {
                filtered.reports[i].dissolved = true
                needsWrite = true
            }
        }
        if needsWrite { try store(filtered) }
        let now = Date.now
        var stageError: Error?
        if Recovery.Stage.cards.deadline(at: now) <= now {
            do {
                for batch in MemoryOrganization.batches(history.filter { ledger.extractedSources.contains($0.id) != true }) {
                    let existing = reports.map(\.recallBatch) + ledger.direct
                    let cards = try await MemoryOrganization.extract(batch, existing:existing, history:history, config:config)
                    try validate(config)
                    var next = ledger
                    for update in cards {
                        func apply(_ cards: inout [Recall]) throws {
                            if let old = update.original {
                                guard let index = cards.firstIndex(where: { $0.recordID == old.recordID }),
                                      try AndroidMemoryTask.json(JSONSerialization.jsonObject(with: JSONEncoder().encode(cards[index]))) ==
                                          AndroidMemoryTask.json(JSONSerialization.jsonObject(with: JSONEncoder().encode(old))) else { throw ChangeFailure.expired }
                                cards[index] = update.card
                            } else { cards.append(update.card) }
                        }
                        if let i = next.reports.firstIndex(where: { $0.date == update.date }) { try apply(&next.reports[i].cards) }
                        else if let i = next.direct.firstIndex(where: { $0.date == update.date }) { try apply(&next.direct[i].cards) }
                        else {
                            guard update.original == nil else { throw ChangeFailure.expired }
                            next.direct.append(RecallBatch(date:update.date,cards:[update.card]))
                        }
                    }
                    next.extractedSources.formUnion(batch.map(\.id))
                    try store(next)
                }
                Recovery.Stage.cards.completed()
            } catch { try Task.checkCancellation(); stageError = error }
        }
        if Recovery.Stage.topics.deadline(at: now) <= now {
            do {
                let pending = history.filter { ledger.partitionedSources.contains($0.id) != true }
                var groups = MemoryOrganization.batches(pending)
                var index = 0
                while index < groups.count {
                    var batch = groups[index]
                    let following = groups.dropFirst(index + 1).first?.first
                    let cutoff = following?.date ?? .now
                    var ids = batch.map(\.id)
                    if ledger.deferredTopicTail == ids {
                        let end = batch.map(MemoryOrganization.endedAt).max() ?? cutoff
                        if following == nil && cutoff.timeIntervalSince(end) < 900 { break }
                        var next = ledger
                        next.partitionedSources.formUnion(ids)
                        next.deferredTopicTail = nil
                        try store(next)
                        index += 1
                        continue
                    }
                    var prior = reports.first { report in
                        guard report.dissolved != true, report.summary.isEmpty, let first = batch.first,
                              let last = report.sourceIDs.compactMap({ byID[$0].map(MemoryOrganization.endedAt) }).max() else { return false }
                        return first.date >= last && first.date.timeIntervalSince(last) < 900 && Calendar.current.isDate(last,inSameDayAs:first.date)
                    }
                    var reduced = false
                    let partition: MemoryOrganization.Partition
                    while true {
                        do {
                            partition = try await MemoryOrganization.partition(batch, previous:prior, history:history, cutoff:reduced ? MemoryOrganization.endedAt(batch.last!) : cutoff, config:config, canDefer:!reduced && following == nil, interveningComplete:!reduced || prior != nil)
                            break
                        } catch ModelError.contextLimit {
                            if batch.count > 1 {
                                let count = batch.count / 2
                                groups.insert(Array(batch.dropFirst(count)), at:index + 1)
                                batch = Array(batch.prefix(count))
                                ids = batch.map(\.id)
                            } else if prior != nil { prior = nil }
                            else { throw ModelError.contextLimit }
                            reduced = true
                        }
                    }
                    try validate(config)
                    var next = ledger
                    for topic in partition.topics {
                        if topic.continuesPrevious == true, let prior, let i = next.reports.firstIndex(where: { $0.sourceIDs == prior.sourceIDs && $0.dissolved != true }) {
                            next.reports[i].sourceIDs += topic.sourceIDs
                        } else if topic.continuesPrevious == true { throw ChangeFailure.expired }
                        else {
                            var new = topic
                            if let i = next.direct.firstIndex(where: { $0.date == topic.date }) { new.cards = next.direct.remove(at:i).cards }
                            next.reports.append(new)
                        }
                    }
                    next.reports.sort { $0.date > $1.date }
                    next.partitionedSources.formUnion(partition.handled)
                    next.deferredTopicTail = ids.filter { !partition.handled.contains($0) }
                    try store(next)
                    if partition.handled.count < batch.count { break }
                    index += 1
                }
                for initial in reports where initial.dissolved != true && initial.summary.isEmpty {
                    var report = initial
                    guard let last = report.sourceIDs.compactMap({ byID[$0].map(MemoryOrganization.endedAt) }).max(), Date.now.timeIntervalSince(last) >= 900 else { continue }
                    repeat {
                        let result = try await MemoryOrganization.summarize(report,rows:history,config:config)
                        try validate(config)
                        var next = ledger
                        guard let i = next.reports.firstIndex(where: { $0.date == report.date && $0.sourceIDs == report.sourceIDs && $0.summary == report.summary && $0.title == report.title && $0.draftCursor == report.draftCursor && $0.dissolved != true }) else { break }
                        var updated = result
                        updated.cards = next.reports[i].cards
                        next.reports[i] = updated
                        try store(next)
                        report = updated
                    } while report.draftCursor != nil
                }
                Recovery.Stage.topics.completed()
            } catch { try Task.checkCancellation(); stageError = stageError ?? error }
        }
        if let stageError { throw stageError }
        guard Recovery.Stage.nightly.deadline(at: now) <= now else { return }
        guard let cutoff = DailyReview.latestCutoff(at:.now), let schema = AndroidMemoryTask.resources["daySchema"] as? AndroidMemoryTask.Object else { return }
        let days = Dictionary(grouping: history.filter { $0.date <= cutoff }) { Calendar.current.startOfDay(for:$0.date) }
        for day in days.keys.sorted() {
            guard let rows = days[day] else { continue }
            let ids = Set(rows.map(\.id))

            let topics = reports.filter { $0.dissolved != true && Calendar.current.isDate($0.date,inSameDayAs:day) }
            let cards = (reports.map(\.recallBatch) + ledger.direct).filter { Calendar.current.isDate($0.date,inSameDayAs:day) }.flatMap(\.cards)
            let overview: AndroidMemoryTask.Object = ["topics":topics.map { ["title":$0.title,"summary":$0.summary] },"cards":cards.map { ["title":$0.title,"text":$0.detail] }]
            let overviewData = try JSONSerialization.data(withJSONObject: overview, options: [.sortedKeys])
            let overviewKey = Data(SHA256.hash(data: overviewData)).base64EncodedString()
            if reviews.contains(where: { $0.date == day && $0.sources == ids && $0.overviewKey == overviewKey }) { continue }
            let batches = MemoryOrganization.batches(rows)
            var draft: DailyReview.Content?
            for (index,batch) in batches.enumerated() {
                let previous: Any = try draft.map { try JSONSerialization.jsonObject(with: JSONEncoder().encode($0)) } ?? NSNull()
                let input: AndroidMemoryTask.Object = ["date":day.formatted(Date.ISO8601FormatStyle(timeZone: .current).year().month().day()),"timezone":TimeZone.current.identifier,
                    "cutoff":Int64(cutoff.timeIntervalSince1970 * 1000),"day_overview":index == 0 ? overview : [:],"previous_draft":previous,
                    "last_batch":index == batches.count - 1,"sources":batch.map { row in
                        ["id":row.id.uuidString,"text":row.transcript,"local_started_at":row.date.formatted(date:.omitted,time:.standard)]
                    }]
                let allowed = Set(batch.map(\.id) + (draft?.highlights.flatMap(\.sources) ?? []))
                draft = try await AndroidMemoryTask.run("summarize_day",schema:schema,inputs:[input],config:config) { args in
                    let result = try AndroidMemoryTask.decode(DailyReview.Content.self,args)
                    try result.validate(sources:allowed)
                    return result
                }
            }
            try validate(config)
            if let draft {
                let updated = (reviews.filter { $0.date != day } + [DailyReview(date:day,sources:ids,content:draft,overviewKey:overviewKey)]).sorted { $0.date > $1.date }
                try database.get().save(DailyReview(date: day, sources: ids, content: draft, overviewKey: overviewKey))
                reviews = updated
            }
        }
        Recovery.Stage.nightly.completed()
    }
}
