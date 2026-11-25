import SwiftUI

enum MarkColor: String, CaseIterable, Codable {
    case red, orange, yellow, green, blue, indigo, purple
    var color: Color {
        switch self { case .red: .red; case .orange: .orange; case .yellow: .yellow; case .green: .green; case .blue: .blue; case .indigo: .indigo; case .purple: .purple }
    }
    var textColor: Color {
        color.mix(with: .primary, by: 0.38)
    }
    var title: String {

        switch self { case .red: String(localized: "红色"); case .orange: String(localized: "橙色"); case .yellow: String(localized: "黄色"); case .green: String(localized: "绿色"); case .blue: String(localized: "蓝色"); case .indigo: String(localized: "靛蓝"); case .purple: String(localized: "紫色") }
    }
}

struct HighlightedText: View {
    let value: String
    var body: some View {
        let words = DisplayVocabulary.shared.highlights
        var text = AttributedString(value)
        for word in words.keys.sorted(by: { $0.count < $1.count }) where !word.isEmpty {
            var remaining = value.startIndex..<value.endIndex
            while let range = value.range(of: word, options: .caseInsensitive, range: remaining) {
                if let start = AttributedString.Index(range.lowerBound, within: text), let end = AttributedString.Index(range.upperBound, within: text) {
                    text[start..<end].foregroundColor = words[word]?.textColor
                }
                remaining = range.upperBound..<value.endIndex
            }
        }
        return Text(text)
    }
}
