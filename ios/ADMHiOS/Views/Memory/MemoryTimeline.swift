import SwiftUI

struct MemoryTimeline: View {
    private enum Mode: String, CaseIterable { case topics = "概览", transcripts = "原文" }
    let reviews: [DailyReview]
    let reports: [MemoryReport]
    let capture: Capture
    @State private var memories: [Memory] = []
    @State private var recordedDays: Set<Date> = []
    private struct LoadKey: Equatable { let day: Date; let revision: Int }
    let retry: () -> Void
    @SceneStorage("memoryReadingMode") private var mode: Mode = .transcripts
    @AppStorage("speakerEnabled") private var speakerEnabled = false
    @SceneStorage("memorySearch") private var query = ""
    @SceneStorage("memoryReadingDay") private var selectedDay: Double?
    private var day: Date { selectedDay.map(Date.init(timeIntervalSinceReferenceDate:)) ?? .now }
    private var daySelection: Binding<Date> {
        Binding(get: { day }, set: { selectedDay = $0.timeIntervalSinceReferenceDate })
    }

    var body: some View {
        List {
            Section {
            switch mode {
            case .topics:
                if query.isEmpty, !Calendar.current.isDateInToday(day), let review = reviews.first(where: { sameDay($0.date) }) {
                    NavigationLink {
                        List {
                            Section(review.content.title) { Text(review.content.body).textSelection(.enabled) }
                    if !review.content.highlights.isEmpty {
                        Section("要点") {
                            ForEach(review.content.highlights.indices, id: \.self) { index in
                                let highlight = review.content.highlights[index]
                                NavigationLink {
                                    List(memories.filter { highlight.sources.contains($0.id) && visible($0) }.sorted { $0.date < $1.date }) { row in transcript(row) }.journalPage().journalReadingWidth().navigationTitle("相关原文")
                                } label: { Text(highlight.text) }
                            }
                        }
                    }
                        }.journalPage().journalReadingWidth().navigationTitle("全天总结")
                    } label: {
                        VStack(alignment: .leading) {
                            Text("全天总结").font(.caption).foregroundStyle(.secondary)
                            Text(review.content.title).font(.headline)
                            Text(review.content.body).font(.subheadline).foregroundStyle(.secondary).lineSpacing(2).lineLimit(3)
                        }
                    }
                }
                let items = reports.filter { sameDay($0.date) && matches([$0.title, $0.summary]) }
                if items.isEmpty { empty("当天暂无主题", symbol: "text.bubble") }
                ForEach(items) { report in
                    let summary = report.summary.trimmingCharacters(in: .whitespacesAndNewlines)
                    NavigationLink {
                        List {
                            if !summary.isEmpty {
                                Section("摘要") { Text(summary).textSelection(.enabled) }
                            }
                            Section("相关原文") {
                                ForEach(memories.filter { report.sourceIDs.contains($0.id) && visible($0) }.sorted { $0.date < $1.date }) { row in transcript(row) }
                            }
                        }.journalPage().journalReadingWidth().navigationTitle(report.title)
                    } label: {
                        VStack(alignment: .leading, spacing: 6) {
                            Text(report.title).font(.headline)
                            if !summary.isEmpty {
                                Text(summary).font(.subheadline).foregroundStyle(.secondary).lineSpacing(2).lineLimit(3)
                            }
                        }.padding(.vertical, 4)
                    }
                }
            case .transcripts:
                let items = memories.filter { sameDay($0.date) && visible($0) && matches([$0.transcript]) }.sorted { $0.date > $1.date }
                let live = Capture.shared.liveText
                let showLive = !speakerEnabled && Calendar.current.isDateInToday(day) && !live.isEmpty && matches([live])
                if showLive {
                    VStack(alignment: .leading, spacing: 6) {
                        Label("实时转写", systemImage: "waveform")
                            .font(.caption.weight(.medium)).foregroundStyle(.secondary)
                        Text(live).messageBubble(outgoing: false)
                    }
                    .listRowBackground(Color.clear).listRowSeparator(.hidden)
                    .listRowInsets(EdgeInsets(top: 8, leading: 12, bottom: 8, trailing: 12))
                    .accessibilityElement(children: .combine).accessibilityIdentifier("live-transcript")
                }
                if items.isEmpty && !showLive { empty("当天暂无原文", symbol: "waveform") }
                ForEach(items) { row in transcript(row, newestFirst: true) }

            }
            }
        }
        .journalPage()
        .fixedPageHeader {
            VStack(spacing: 2) {
                dateSelector
                modePicker.pickerStyle(.segmented).padding(.vertical, 4)
            }
        }
        .searchable(text: $query, prompt: mode == .topics ? "搜索当天主题" : "搜索当天原文")
        .task(id: LoadKey(day: Calendar.current.startOfDay(for: day), revision: capture.transcriptRevision)) {
            guard let interval = Calendar.current.dateInterval(of: .day, for: day) else { return }
            do {
                let rows = try await capture.history(in: interval)
                let days = try await capture.recordedDays()
                try Task.checkCancellation()
                memories = rows
                recordedDays = days
            } catch { if !Task.isCancelled { capture.error = error.localizedDescription } }
        }
        .refreshable { retry() }
    }

    private var dateSelector: some View {
        MemoryDaySelector(date: daySelection, contentDays: recordedDays.union(reports.map { Calendar.current.startOfDay(for: $0.date) }), summaryDays: Set(reviews.map { Calendar.current.startOfDay(for: $0.date) }))
    }

    private var modePicker: some View {
        Picker("记忆视图", selection: $mode) {
            ForEach(Mode.allCases, id: \.self) { Text(LocalizedStringKey($0.rawValue)).tag($0) }
        }
    }

    private func matches(_ fields: [String]) -> Bool {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return term.isEmpty || fields.contains { $0.localizedCaseInsensitiveContains(term) }
    }

    private func visible(_ memory: Memory) -> Bool {
        if let parts = memory.parts, !parts.isEmpty { return parts.contains { MemoryDisplayFilter.visible($0.text) } }
        return MemoryDisplayFilter.visible(memory.transcript)
    }

    private func sameDay(_ date: Date) -> Bool { Calendar.current.isDate(day, inSameDayAs: date) }

    private func empty(_ title: LocalizedStringKey, symbol: String) -> some View {
        let searching = !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let topics = mode == .topics
        return CollectionEmptyRow(
            title: searching ? "无搜索结果" : title,
            symbol: searching ? "magnifyingglass" : symbol,
            detail: searching ? "试试其他关键词，或更换日期。" : topics ? "当天对话整理出的主题会显示在这里。" : "当天录音转写的内容会按时间显示在这里。",
            latest: searching ? nil : topics ? reports.map(\.date).max() : recordedDays.max(),
            date: daySelection
        )
    }

    @ViewBuilder private func transcript(_ row: Memory, newestFirst: Bool = false) -> some View {
        if let content = MemoryDisplayFilter.evidence(row) {
            VStack(spacing: 8) {
                if let parts = content.parts, !parts.isEmpty {
                    let indices = parts.indices.sorted { newestFirst ? parts[$0].start > parts[$1].start : parts[$0].start < parts[$1].start }
                    ForEach(indices, id: \.self) { index in
                        let part = parts[index]
                        let turns = (row.speakers ?? []).filter { $0.end > part.start && $0.start < part.end }
                        utterance(part.text, date: row.date.addingTimeInterval(Double(part.start)),
                                  mine: !turns.isEmpty && turns.allSatisfy(\.isSelf))
                    }
                } else {
                    let turns = row.speakers ?? []
                    utterance(content.transcript, date: row.date, mine: !turns.isEmpty && turns.allSatisfy(\.isSelf))
                }
            }
            .listRowSeparator(.hidden).listRowBackground(Color.clear)
            .listRowInsets(EdgeInsets(top: 8, leading: 12, bottom: 8, trailing: 12))
            .accessibilityElement(children: .contain).accessibilityIdentifier("transcript-row")
        }
    }

    private func utterance(_ text: String, date: Date, mine: Bool) -> some View {
        VStack(alignment: mine ? .trailing : .leading, spacing: 4) {
            HStack(spacing: 4) {
                if mine { Text("我 ·") }
                Text(date, style: .time)
            }.font(.caption2).foregroundStyle(.secondary)
            HighlightedText(value: text).textSelection(.enabled)
                .messageBubble(outgoing: mine)
        }
        .padding(mine ? .leading : .trailing, 40)
        .frame(maxWidth: .infinity, alignment: mine ? .trailing : .leading)
    }
}
