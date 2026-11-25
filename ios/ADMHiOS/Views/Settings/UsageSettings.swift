import SwiftUI

struct UsageSettings: View {
    enum Period: String, CaseIterable {
        case day = "日", week = "周", month = "月", year = "年", all = "全部"
        var component: Calendar.Component {
            switch self { case .day: .day; case .week: .weekOfYear; case .month: .month; case .year: .year; case .all: .era }
        }
    }
    @State private var rows: [UsageEntry] = []
    @State private var loading = true
    @State private var readFailed = false
    @State private var period: Period = .day
    @State private var offset = 0
    private var interval: DateInterval? {
        guard period != .all else { return nil }
        var calendar = Calendar.current
        calendar.firstWeekday = 2
        let day = calendar.date(byAdding: period.component, value: -offset, to: .now) ?? .now
        return calendar.dateInterval(of: period.component, for: day)
    }
    var body: some View {
        Form {
            if loading { ActivityStatusLabel("正在读取用量").font(.subheadline).foregroundStyle(.secondary) }
            else if readFailed {
                Section { Text("无法读取用量记录"); Button("重试") { Task { await load() } } }
            } else if rows.isEmpty {
                Text("此时段暂无模型请求").foregroundStyle(.secondary)
            } else {
                Section("用量") {
                    let complete = rows.filter { !$0.incomplete }.count
                    if complete == 0 && !rows.contains(where: { $0.total > 0 }) {
                        Text("暂无完整用量").font(.headline)
                    } else {
                        number(complete == rows.count ? "总 Token" : "已知用量", rows, \.total)
                        number("输入", rows, \.input)
                        number("输出", rows, \.output)
                        number("缓存输入", rows, \.cached)
                        number("推理", rows, \.reasoning)
                    }
                    LabeledContent("请求", value: rows.count.formatted())
                    if complete < rows.count {
                        LabeledContent("用量统计覆盖", value: String(localized: "\(complete) / \(rows.count) 次请求"))
                    }
                }
                Section("按用途") {
                    let groups = Dictionary(grouping: rows) { UsageCategory(purpose: $0.purpose) }
                    ForEach(UsageCategory.allCases, id: \.self) { category in
                        let items = groups[category] ?? []
                        VStack(alignment: .leading, spacing: 4) {
                            if !items.isEmpty && items.allSatisfy({ $0.incomplete && $0.total == 0 }) {
                                LabeledContent(LocalizedStringKey(category.rawValue)) { Text("暂无完整用量") }
                                Text("\(items.count) 次请求").font(.footnote).foregroundStyle(.secondary)
                            } else {
                                number(category.rawValue, items, \.total)
                                if !items.isEmpty {
                                    Text("输入 \(formatted(items, \.input)) · 输出 \(formatted(items, \.output)) · \(items.count) 次请求")
                                        .font(.footnote).foregroundStyle(.secondary)
                                }
                            }
                        }
                    }
                }
            }
        }.journalPage()
        .fixedPageHeader {
            VStack(alignment: .leading, spacing: 6) {
                Picker("统计周期", selection: $period) {
                    ForEach(Period.allCases, id: \.self) { Text(LocalizedStringKey($0.rawValue)).tag($0) }
                }
                .pickerStyle(.segmented)
                if let interval {
                    HStack(spacing: 0) {
                        Text(periodTitle(interval))
                            .font(.subheadline.weight(.medium))
                            .accessibilityIdentifier("usage-range")
                        Spacer(minLength: 4)
                        periodButton("上一期", symbol: "chevron.backward") { offset += 1 }
                        periodButton("下一期", symbol: "chevron.forward") { offset -= 1 }
                            .disabled(offset == 0)
                    }
                }
            }
        }
        .navigationTitle("Token 用量").task(id: interval) { await load() }
        .onChange(of: period) { offset = 0 }
    }
    private func load() async {
        loading = true

        do { let result = try await UsageLog.shared.entries(in: interval); try Task.checkCancellation(); rows = result; readFailed = false }
        catch is CancellationError { return }
        catch { readFailed = true }
        loading = false
    }

    private func periodTitle(_ range: DateInterval) -> String {
        switch period {
        case .day: return range.start.formatted(.dateTime.year().month().day().weekday(.abbreviated))
        case .week:
            let last = Calendar.current.date(byAdding: .day, value: -1, to: range.end) ?? range.start
            return (range.start..<last).formatted(.interval.year().month().day())
        case .month: return range.start.formatted(.dateTime.year().month(.wide))
        case .year: return range.start.formatted(.dateTime.year())
        case .all: return period.rawValue
        }
    }

    private func periodButton(_ title: LocalizedStringKey, symbol: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Label(title, systemImage: symbol)
                .labelStyle(.iconOnly).font(.body.weight(.medium))
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .buttonStyle(.borderless).tint(.secondary)
    }

    private func number(_ label: String, _ rows: [UsageEntry], _ key: KeyPath<UsageEntry, Int>) -> some View {
        LabeledContent(LocalizedStringKey(label), value: formatted(rows, key)).accessibilityValue(rows.reduce(0) { $0 + $1[keyPath: key] }.formatted())
    }

    private func formatted(_ rows: [UsageEntry], _ key: KeyPath<UsageEntry, Int>) -> String {
        let total = rows.reduce(0) { $0 + $1[keyPath: key] }
        let divisor = total >= 1_000_000 ? 1_000_000 : total >= 1_000 ? 1_000 : 1
        let suffix = divisor == 1_000_000 ? "M" : divisor == 1_000 ? "k" : ""
        let display = (Double(total) / Double(divisor)).formatted(.number.precision(.fractionLength(0...1)))
        return display + suffix
    }
}
