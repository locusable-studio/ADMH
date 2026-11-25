import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

struct CaptureControl: ControlWidget {
    struct Provider: ControlValueProvider {
        var previewValue: Bool { true }
        func currentValue() async throws -> Bool { SharedMemory.isRecording }
    }

    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: SharedMemory.control, provider: Provider()) { active in
            ControlWidgetToggle("全天记忆", isOn: active, action: SetCaptureIntent()) { active in
                Label(active ? "录音中" : "已关闭", systemImage: active ? "mic.fill" : "mic.slash")
            }
        }
        .displayName("全天记忆")
        .description("查看和切换全天记忆录音")
    }
}

struct MemoryEntry: TimelineEntry {
    var date: Date = .now
    var recording = false
    var headlines: [String] = []
}

struct MemoryProvider: TimelineProvider {
    var kind: String

    func placeholder(in context: Context) -> MemoryEntry {
        let examples = kind == SharedMemory.topics
            ? [String(localized: "周末骑行路线"), String(localized: "周会里的三个决定"), String(localized: "最近读过的书"), String(localized: "厨房改造计划")]
            : [String(localized: "取回修好的相机"), String(localized: "把书还给小林"), String(localized: "周六去看展"), String(localized: "整理旅行照片")]
        return MemoryEntry(recording: true, headlines: examples)
    }

    func getSnapshot(in context: Context, completion: @escaping (MemoryEntry) -> Void) {
        completion(context.isPreview ? placeholder(in: context) : entry())
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<MemoryEntry>) -> Void) {
        let tomorrow = Calendar.current.dateInterval(of: .day, for: .now)!.end
        let entries = kind == SharedMemory.status ? [entry()] : [entry(), MemoryEntry(date: tomorrow)]
        completion(Timeline(entries: entries, policy: .after(kind == SharedMemory.status ? min(tomorrow, Date.now.addingTimeInterval(300)) : tomorrow)))
    }

    private func entry() -> MemoryEntry {
        if kind == SharedMemory.status { return MemoryEntry(recording: SharedMemory.isRecording) }
        let now = Date.now
        let titles = try? JournalDatabase.shared.get().widgetTitles(topics: kind == SharedMemory.topics, on: now)
        return MemoryEntry(date: now, headlines: titles ?? [])
    }
}

struct CaptureWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: SharedMemory.status, provider: MemoryProvider(kind: SharedMemory.status)) { entry in
            Toggle(isOn: entry.recording, intent: SetCaptureIntent(value: !entry.recording)) {
                VStack(alignment: .leading, spacing: 2) {
                    Label("全天记忆", systemImage: entry.recording ? "waveform" : "mic.slash")
                        .font(.headline).widgetAccentable()
                    Text(entry.recording ? "录音中" : "已关闭").font(.caption)
                }
            }
            .tint(.red)
            .containerBackground(for: .widget) { Color.clear }
        }
        .configurationDisplayName("全天记忆")
        .description("在锁屏查看和切换录音")
        .supportedFamilies([.accessoryRectangular])
    }
}

private struct HighlightsContent: View {
    @Environment(\.widgetFamily) private var family
    let entry: MemoryEntry
    let title: LocalizedStringKey
    let symbol: String

    var body: some View {
        let limit = family == .systemLarge ? 8 : family == .systemMedium ? 4 : 3
        let rows = entry.headlines.prefix(limit)
        return VStack(alignment: .leading, spacing: 0) {
            Label(title, systemImage: symbol)
                .padding(.bottom, 5)

            if rows.isEmpty {
                Text("暂无内容")
            } else {
                ForEach(Array(rows.enumerated()), id: \.offset) { index, headline in
                    if index > 0 { Divider() }
                    Text(verbatim: headline)
                        .lineLimit(rows.count == 1 ? 3 : 1)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.vertical, family == .systemMedium ? 3 : 5)
                }
            }
        }
        .font(.caption)
        .foregroundStyle(.primary)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }
}

struct HighlightsWidget {
    let kind: String
    let title: LocalizedStringKey
    let symbol: String
    let route: String

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: MemoryProvider(kind: kind)) { entry in
            HighlightsContent(entry: entry, title: title, symbol: symbol)
            .privacySensitive()
            .widgetURL(URL(string: "admh://\(route)"))
            .containerBackground(.fill.tertiary, for: .widget)
        }
        .configurationDisplayName(title)
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}

@main
struct ADMHWidgets: WidgetBundle {
    var body: some Widget {
        CaptureLiveActivity()
        CaptureControl()
        CaptureWidget()
        TopicsWidget()
        RecallsWidget()
    }
}

struct TopicsWidget: Widget {
    var body: some WidgetConfiguration {
        HighlightsWidget(kind: SharedMemory.topics, title: "已生成主题", symbol: "text.bubble", route: "memory").body
    }
}

struct RecallsWidget: Widget {
    var body: some WidgetConfiguration {
        HighlightsWidget(kind: SharedMemory.recalls, title: "回忆", symbol: "rectangle.on.rectangle", route: "recall").body
    }
}

private struct CaptureLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: CaptureActivityAttributes.self) { context in
            HStack(spacing: 12) {
                Image(systemName: "waveform")
                    .font(.title2).foregroundStyle(.red)
                    .frame(width: 44, height: 44)
                    .background(.red.opacity(0.12), in: Circle()).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 3) {
                    Text("全天记忆").font(.headline)
                    Text("持续录音中").font(.subheadline).foregroundStyle(.secondary)
                }
                Spacer(minLength: 8)
                Text(context.attributes.started, style: .timer).font(.title3.monospacedDigit()).fixedSize()
            }
            .padding(16)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Label("全天记忆", systemImage: "waveform").font(.headline)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    Text(context.attributes.started, style: .timer).font(.headline.monospacedDigit()).fixedSize()
                }
            } compactLeading: { Image(systemName: "waveform").foregroundStyle(.red) }
              compactTrailing: { Text(context.attributes.started, style: .timer).monospacedDigit().frame(maxWidth: 52) }
              minimal: { Image(systemName: "waveform") }
        }
    }
}
