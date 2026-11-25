import Foundation

enum MemoryDisplayFilter {
    private static let singleWord = try! NSRegularExpression(pattern: #"^[\p{P}\p{Z}\s]*(\p{L}[\p{L}\p{M}]*(?:['’]\p{L}[\p{L}\p{M}]*)*)[\p{P}\p{Z}\s]*$"#)
    private static let spaced = "Latin Cyrillic Greek Arabic Hebrew Armenian Georgian Devanagari Bengali Gurmukhi Gujarati Oriya Tamil Telugu Kannada Malayalam Sinhala Ethiopic".split(separator: " ").map { script in
        try! NSRegularExpression(pattern: #"^[\p{\#(script)}\p{M}'’]+$"#)
    }

    static func visibleLines(_ text: String) -> String {
        text.components(separatedBy: .newlines).filter(visible).joined(separator: "\n")
    }

    static func evidence(_ memory: Memory) -> Memory? {
        var copy = memory
        if let parts = memory.parts, !parts.isEmpty {
            copy.parts = parts.compactMap { part in
                let text = visibleLines(part.text)
                guard !text.isEmpty else { return nil }
                return TranscriptPart(start: part.start, end: part.end, text: text)
            }
            copy.transcript = (copy.parts ?? []).map(\.text).joined(separator: "\n")
        } else {
            copy.transcript = visibleLines(memory.transcript)
        }
        return copy.transcript.isEmpty ? nil : copy
    }

    static func visible(_ text: String) -> Bool {
        if let match = singleWord.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
           let range = Range(match.range(at: 1), in: text) {
            let word = String(text[range])
            if spaced.contains(where: { $0.firstMatch(in: word, range: NSRange(word.startIndex..., in: word)) != nil }) { return false }
        }
        let ignored = CharacterSet.punctuationCharacters.union(.whitespacesAndNewlines)
        let chars = text.unicodeScalars.filter { !ignored.contains($0) }
        if Set(chars).count <= 1 { return false }
        if chars.count > 2 { return true }
        let short = String(String.UnicodeScalarView(chars))
        if short.range(of: #"^[\p{Hangul}]+$"#, options: .regularExpression) != nil { return false }
        let kana = short.range(of: #"[\p{Hiragana}\p{Katakana}]"#, options: .regularExpression) != nil
        return !kana || short.range(of: #"^[\p{Hiragana}\p{Katakana}\p{Han}ーｰ]+$"#, options: .regularExpression) == nil
    }
}
