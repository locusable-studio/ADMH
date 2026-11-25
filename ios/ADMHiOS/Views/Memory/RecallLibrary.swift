import SwiftUI

struct RecallLibrary: View {
    let reports: [RecallBatch]
    let summaryDays: Set<Date>
    @SceneStorage("recallReadingDay") private var selectedDay: Double?
    private var date: Date { selectedDay.map(Date.init(timeIntervalSinceReferenceDate:)) ?? .now }
    private var daySelection: Binding<Date> {
        Binding(get: { date }, set: { selectedDay = $0.timeIntervalSinceReferenceDate })
    }
    @SceneStorage("recallSearch") private var query = ""

    private struct Row: Identifiable {
        let report: Date
        let index: Int
        let card: Recall
        var id: String { "\(report.timeIntervalSinceReferenceDate):\(index)" }
    }

    private var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }

    private var rows: [Row] {
        reports.filter { Calendar.current.isDate($0.date, inSameDayAs: date) }.flatMap { report in
            report.cards.enumerated().compactMap { index, card -> Row? in
                guard Self.matches(card, query: term) else { return nil }
                return Row(report: report.date, index: index, card: card)
            }
        }
    }

    static func matches(_ card: Recall, query: String) -> Bool {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if term.isEmpty { return true }
        var fields = (card.tags ?? []) + [card.title, card.detail, CardKind(category: card.category).title]
        if let ledger = card.ledger { fields += [ledger.amount, ledger.currency, ledger.formatted] + ledger.people + ledger.items }
        if let measurement = card.measurement { fields += [measurement.metric, measurement.value, measurement.unit] }
        if let locations = card.locations { fields += locations.flatMap { [$0.name, $0.location] } }
        return fields.contains { $0.localizedCaseInsensitiveContains(term) }
    }

    var body: some View {
        List {
            Section {
                if rows.isEmpty {
                    CollectionEmptyRow(
                        title: term.isEmpty ? "当天暂无回忆卡片" : "没有找到匹配的回忆",
                        symbol: term.isEmpty ? "rectangle.stack" : "magnifyingglass",
                        detail: term.isEmpty ? "保存的待办、笔记和物品位置会显示在这里。" : "试试其他关键词，或更换日期。",
                        latest: term.isEmpty ? reports.lazy.filter { !$0.cards.isEmpty }.map(\.date).max() : nil,
                        date: daySelection
                    )
                }
                ForEach(rows) { row in
                    VStack(alignment: .leading, spacing: 6) {
                        HighlightedText(value: row.card.title).font(.headline)
                        if let entry = row.card.ledger {
                            Text(entry.formatted).font(.title3.monospacedDigit())
                            let details = (entry.people + entry.items).filter { !$0.isEmpty }.joined(separator: "、")
                            if !details.isEmpty { Text(details).font(.subheadline).foregroundStyle(.secondary) }
                        } else if let entry = row.card.measurement {
                            Text(entry.metric).font(.subheadline)
                            Text(entry.value + " " + entry.unit).font(.title3.monospacedDigit())
                        } else if let locations = row.card.locations {
                            ForEach(Array(locations.enumerated()), id: \.offset) { _, item in
                                LabeledContent(item.name, value: item.location.isEmpty ? String(localized: "未记录位置") : item.location)
                            }
                        }
                        if !row.card.detail.isEmpty {
                            HighlightedText(value: row.card.detail).font(.subheadline).foregroundStyle(.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        if let due = row.card.reminderAt ?? row.card.suggestedReminderAt {
                            HStack(spacing: 4) {
                                Text("提醒时间")
                                Text(due, format: .dateTime.year().month().day().hour().minute())
                            }
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        }
                        HStack(spacing: 6) {
                            Text(CardKind(category: row.card.category).title)
                            if row.card.completed == true { Label("已完成", systemImage: "checkmark.circle") }
                            Spacer()
                            Text(row.report, format: .dateTime.hour().minute()).monospacedDigit()
                        }.font(.caption).foregroundStyle(.secondary)
                    }.padding(.vertical, 4)
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("recall-card")
                }
            }
        }
        .journalPage()
        .fixedPageHeader {
            MemoryDaySelector(date: daySelection, contentDays: Set(reports.filter { !$0.cards.isEmpty }.map { Calendar.current.startOfDay(for: $0.date) }), summaryDays: summaryDays)
        }
        .searchable(text: $query, prompt: "搜索当天的回忆")
    }
}
