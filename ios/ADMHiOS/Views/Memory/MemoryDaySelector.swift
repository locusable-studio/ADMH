import SwiftUI
import UIKit

struct MemoryDaySelector: View {
    @Binding var date: Date
    let contentDays: Set<Date>
    let summaryDays: Set<Date>
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var expanded = false
    private let calendar = Calendar.current

    var body: some View {
        HStack(spacing: 0) {
            Button { expanded = true } label: {
                HStack(spacing: 6) {
                    Image(systemName: "calendar").foregroundStyle(.secondary)
                    Text(date, format: labelFormat).fontWeight(.medium)
                        .contentTransition(reduceMotion ? .identity : .numericText(value: date.timeIntervalSinceReferenceDate))
                        .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: date)
                    Image(systemName: "chevron.down").font(.caption2.weight(.semibold)).foregroundStyle(.secondary)
                }
                .font(.subheadline)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text(date, format: .dateTime.year().month().day().weekday(.wide)))
            .accessibilityHint("打开日历选择日期")
            .accessibilityIdentifier("choose-memory-day")
            .popover(isPresented: $expanded) {
                VStack(spacing: 0) {
                    MarkedCalendar(date: $date, content: contentDays, summaries: summaryDays) { expanded = false }
                        .fixedSize(horizontal: false, vertical: true)
                    Divider()
                    Button("回到今天") { date = .now; expanded = false }
                        .font(.subheadline.weight(.medium))
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .padding(.horizontal, 12)
                .padding(.top, 8)
                .frame(width: 320)
                .presentationCompactAdaptation(.popover)
            }
            Spacer(minLength: 4)
            dayButton("前一天", symbol: "chevron.backward", offset: -1)
            dayButton("后一天", symbol: "chevron.forward", offset: 1)
                .disabled(calendar.isDateInToday(date))
        }
    }

    private var labelFormat: Date.FormatStyle {
        let format = Date.FormatStyle.dateTime.month().day().weekday(.abbreviated)
        return calendar.isDate(date, equalTo: .now, toGranularity: .year) ? format : format.year()
    }

    private func dayButton(_ title: LocalizedStringKey, symbol: String, offset: Int) -> some View {
        Button { move(offset) } label: {
            Label(title, systemImage: symbol)
                .labelStyle(.iconOnly)
                .font(.body.weight(.medium))
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .tint(.secondary)
    }

    private func move(_ days: Int) {
        if let next = calendar.date(byAdding: .day, value: days, to: date) { date = min(next, .now) }
    }
}

private struct MarkedCalendar: UIViewRepresentable {
    @Binding var date: Date
    let content: Set<Date>
    let summaries: Set<Date>
    let didSelect: () -> Void
    private let calendar = Calendar.current

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UICalendarView {
        let view = UICalendarView()
        view.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        view.directionalLayoutMargins = .zero
        view.calendar = calendar
        view.availableDateRange = DateInterval(start: .distantPast, end: calendar.dateInterval(of: .day, for: .now)!.end.addingTimeInterval(-1))
        view.delegate = context.coordinator
        view.selectionBehavior = UICalendarSelectionSingleDate(delegate: context.coordinator)
        return view
    }

    func sizeThatFits(_ proposal: ProposedViewSize, uiView: UICalendarView, context: Context) -> CGSize? {
        guard let width = proposal.width, width.isFinite else { return nil }
        let size = uiView.systemLayoutSizeFitting(CGSize(width: width, height: UIView.layoutFittingCompressedSize.height),
            withHorizontalFittingPriority: .required, verticalFittingPriority: .fittingSizeLevel)
        return CGSize(width: width, height: size.height)
    }

    func updateUIView(_ view: UICalendarView, context: Context) {
        let previous = context.coordinator.parent
        context.coordinator.parent = self
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        if let selection = view.selectionBehavior as? UICalendarSelectionSingleDate, selection.selectedDate != parts {
            selection.setSelected(parts, animated: false)
            view.setVisibleDateComponents(parts, animated: false)
        }
        let changed = previous.content.symmetricDifference(content).union(previous.summaries.symmetricDifference(summaries))
        if !changed.isEmpty { view.reloadDecorations(forDateComponents: changed.map { calendar.dateComponents([.year, .month, .day], from: $0) }, animated: false) }
    }

    final class Coordinator: NSObject, UICalendarViewDelegate, UICalendarSelectionSingleDateDelegate {
        var parent: MarkedCalendar
        init(_ parent: MarkedCalendar) { self.parent = parent }
        func dateSelection(_ selection: UICalendarSelectionSingleDate, didSelectDate components: DateComponents?) {
            guard let components, let selected = parent.calendar.date(from: components) else { return }
            parent.date = selected
            parent.didSelect()
        }
        func calendarView(_ calendarView: UICalendarView, decorationFor components: DateComponents) -> UICalendarView.Decoration? {
            guard let day = parent.calendar.date(from: components) else { return nil }
            if parent.summaries.contains(day) { return .image(UIImage(systemName: "text.alignleft"), color: .tintColor, size: .small) }
            return parent.content.contains(day) ? .default(color: .secondaryLabel, size: .small) : nil
        }
    }
}
