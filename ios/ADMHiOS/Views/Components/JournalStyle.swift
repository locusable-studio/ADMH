import SwiftUI

struct ActivityStatusLabel: View {
    let title: LocalizedStringKey

    init(_ title: LocalizedStringKey) {
        self.title = title
    }

    var body: some View {
        HStack(spacing: 8) {
            ProgressView().controlSize(.small).accessibilityHidden(true)
            Text(title)
        }
    }
}

extension View {
    func messageBubble(outgoing: Bool) -> some View {
        self.font(.body)
            .multilineTextAlignment(.leading)
            .foregroundStyle(.primary)
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .background(
                outgoing ? Color(uiColor: .systemBlue).opacity(0.16) : Color(uiColor: .systemGray5),
                in: RoundedRectangle(cornerRadius: 20, style: .continuous)
            )
    }

    func fixedPageHeader<Header: View>(@ViewBuilder _ header: () -> Header) -> some View {
        self.contentMargins(.top, 0, for: .scrollContent)
            .safeAreaBar(edge: .top, spacing: 0) {
                header()
                    .padding(.horizontal, 16)
                    .padding(.bottom, 4)
                    .frame(maxWidth: .infinity)
                    .background(Color(uiColor: .systemGroupedBackground))
            }
        .navigationBarTitleDisplayMode(.inline)
    }

    func pageActionInsets() -> some View {
        frame(maxWidth: 540).padding(.horizontal, 16).padding(.vertical, 8)
            .frame(maxWidth: .infinity)
            .background(Color(uiColor: .systemGroupedBackground))
    }

    func journalReadingWidth() -> some View {
        frame(maxWidth: 700)
            .frame(maxWidth: .infinity)
            .background(Color(uiColor: .systemGroupedBackground))
    }

    func journalPage() -> some View {
        listSectionSpacing(.compact)
            .scrollDismissesKeyboard(.interactively)
    }
}

struct JournalEmptyState: View {
    let title: LocalizedStringKey
    let symbol: String
    let detail: LocalizedStringKey

    var body: some View {
        ContentUnavailableView {
            Label {
                Text(title).font(.headline)
            } icon: {
                Image(systemName: symbol)
                    .font(.title.weight(.regular))
                    .symbolRenderingMode(.hierarchical)
                    .foregroundStyle(.secondary)
            }
        } description: {
            Text(detail).font(.subheadline)
        }
        .fixedSize(horizontal: false, vertical: true)
        .accessibilityElement(children: .combine)
    }
}

struct CollectionEmptyRow: View {
    let title: LocalizedStringKey
    let symbol: String
    let detail: LocalizedStringKey
    var latest: Date?
    @Binding var date: Date

    var body: some View {
        VStack(spacing: 8) {
            JournalEmptyState(title: title, symbol: symbol, detail: detail)
            if let latest, !Calendar.current.isDate(latest, inSameDayAs: date) {
                Button { date = latest } label: {
                    Label("查看最近记录（\(latest.formatted(date: .abbreviated, time: .omitted))）", systemImage: "calendar")
                        .font(.subheadline).frame(minHeight: 44)
                }.buttonStyle(.borderless).accessibilityIdentifier("latest-collection-day")
            }
        }
        .frame(maxWidth: .infinity).padding(.vertical, 8)
        .listRowBackground(Color.clear).listRowSeparator(.hidden)
    }
}
