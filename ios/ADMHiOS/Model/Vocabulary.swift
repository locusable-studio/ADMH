import GRDB
import SwiftUI

struct Vocabulary {

    let words: [String]

    init(_ text: String) throws {
        var seen = Set<String>()
        let words = text.components(separatedBy: .newlines).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && seen.insert($0).inserted }
        guard text.utf16.count <= 20000, words.count <= 500, words.allSatisfy({
            (2...64).contains($0.utf16.count) && $0.contains(where: \.isLetter) &&
            $0.rangeOfCharacter(from: .controlCharacters) == nil
        }) else { throw NSError(domain: "ADMH", code: 3, userInfo: [NSLocalizedDescriptionKey: String(localized: "最多保存 500 个词，每词 2 至 64 个字符且包含字母或汉字，总长度不超过 20000 个字符。")]) }
        self.words = words
    }

    func correct(_ text: String) -> String {
        guard !words.isEmpty else { return text }
        var cache: [Character: String] = [:]
        func sound(_ c: Character) -> String {
            if let cached = cache[c] { return cached }
            let value = String(c)
            let key: String
            if value.range(of: #"^\p{Han}$"#, options: .regularExpression) != nil {
                key = "han:" + (value.applyingTransform(.mandarinToLatin, reverse: false) ?? value).folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "en_US_POSIX"))
            } else { key = "text:" + value.lowercased() }
            cache[c] = key
            return key
        }
        func latinWord(_ c: Character) -> Bool { c.isNumber || (c.isASCII && c.isLetter) || c == "_" }
        let entries = Dictionary(grouping: words, by: { $0.map(sound) })
        let lengths = Set(entries.keys.map(\.count)).sorted(by: >)
        let chars = Array(text)
        let sounds = chars.map(sound)
        var result = ""
        var index = 0
        while index < chars.count {
            var consumed = 0
            for length in lengths where index + length <= chars.count {
                let end = index + length
                if index > 0 && latinWord(chars[index]) && latinWord(chars[index - 1]) { continue }
                if end < chars.count && latinWord(chars[end - 1]) && latinWord(chars[end]) { continue }
                guard let candidates = entries[Array(sounds[index..<end])] else { continue }
                let original = String(chars[index..<end])
                result += candidates.count == 1 ? candidates[0] : original
                consumed = length
                break
            }
            if consumed == 0 { result.append(chars[index]); consumed = 1 }
            index += consumed
        }
        return result
    }

    static func apply(_ text: String) -> String {
        (try? Vocabulary(VocabularyPatch.load("custom").keys.sorted().joined(separator: "\n")).correct(text)) ?? text
    }
}

struct VocabularyPatch: Equatable, Codable {
    let list: String
    let before: [String:String]
    let after: [String:String]

    static func load(_ list: String, database: JournalDatabase? = nil) throws -> [String:String] {
        let store = try database ?? JournalDatabase.shared.get()
        return try store.queue.read { try load(list, in: $0) }
    }

    static func load(_ list: String, in db: Database) throws -> [String:String] {
        guard ["custom", "highlight"].contains(list) else { throw OrganizationFailure.invalid }
        let rows = try Row.fetchAll(db, sql: "SELECT term, color FROM vocabulary WHERE list=?", arguments: [list])
        return Dictionary(uniqueKeysWithValues: rows.map { ($0["term"], $0["color"]) })
    }

    func write(in db: Database) throws {
        let current = try Self.load(list, in: db)
        guard current == before else { throw ChangeFailure.expired }
        if list == "custom" { _ = try Vocabulary(after.keys.sorted().joined(separator: "\n")) }
        for term in before.keys where after[term] == nil {
            try db.execute(sql: "DELETE FROM vocabulary WHERE list=? AND term=?", arguments: [list, term])
        }
        for (term, color) in after where before[term] != color {
            try db.execute(sql: "INSERT OR REPLACE INTO vocabulary VALUES (?, ?, ?)", arguments: [list, term, color])
        }
    }

    func write(database: JournalDatabase? = nil) throws {
        let store = try database ?? JournalDatabase.shared.get()
        try store.queue.write { try write(in: $0) }
        NotificationCenter.default.post(name: .vocabularyChanged, object: nil)
    }

    static func proposal(_ args: [String:Any], database: JournalDatabase? = nil) throws -> Self {
        guard let list = args["vocabulary"] as? String, let operation = args["operation"] as? String else { throw OrganizationFailure.invalid }
        let before = try load(list,database:database)
        var after = before
        let term = (args["term"] as? String)?.trimmingCharacters(in:.whitespacesAndNewlines)
        func key(_ term: String) -> String? {
            before.keys.first { list == "highlight" ? $0.caseInsensitiveCompare(term) == .orderedSame : $0 == term }
        }
        if operation == "delete" {
            guard (term == nil) != (args["terms"] == nil), args["color"] == nil, args["new_term"] == nil else { throw OrganizationFailure.invalid }
            let names = (args["terms"] as? [String]) ?? [term!]
            let keys = try names.map { name -> String in guard let old = key(name) else { throw OrganizationFailure.invalid }; return old }
            guard !keys.isEmpty, Set(keys).count == keys.count else { throw OrganizationFailure.invalid }
            for key in keys { after.removeValue(forKey:key) }
        } else {
            guard let term, !term.isEmpty, args["terms"] == nil,
                  args["color"] == nil || list == "highlight" else { throw OrganizationFailure.invalid }
            let old = key(term)
            let color = (args["color"] as? String)?.lowercased()
            if let color, MarkColor(rawValue:color) == nil { throw OrganizationFailure.invalid }
            let new = (args["new_term"] as? String ?? term).trimmingCharacters(in:.whitespacesAndNewlines)
            guard !new.isEmpty, new.utf16.count <= 64, !new.contains(where: \.isNewline) else { throw OrganizationFailure.invalid }
            let value = color ?? old.flatMap { before[$0] } ?? (list == "highlight" ? "red" : "")
            if operation == "create" {
                guard args["new_term"] == nil, old == nil || before[old!] == value else { throw OrganizationFailure.invalid }
                after[old ?? new] = value
            } else {
                guard operation == "edit", let old, args["new_term"] != nil || color != nil,
                      key(new) == nil || key(new) == old else { throw OrganizationFailure.invalid }
                after.removeValue(forKey:old)
                after[new] = value
            }
            guard after.count <= 500 else { throw OrganizationFailure.invalid }
            if list == "custom" { _ = try Vocabulary(after.keys.joined(separator:"\n")) }
        }
        return Self(list:list,before:before,after:after)
    }
}

extension Notification.Name {
    static let vocabularyChanged = Notification.Name("ADMH.vocabularyChanged")
}

@MainActor @Observable final class DisplayVocabulary {
    static let shared = DisplayVocabulary()
    private(set) var custom: [String:String] = [:]
    private(set) var highlights: [String:MarkColor] = [:]
    private var observer: NSObjectProtocol?

    private init() {
        reload()
        observer = NotificationCenter.default.addObserver(forName: .vocabularyChanged, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { DisplayVocabulary.shared.reload() }
        }
    }

    private func reload() {
        if let values = try? VocabularyPatch.load("custom") { custom = values }
        if let values = try? VocabularyPatch.load("highlight") { highlights = values.compactMapValues(MarkColor.init(rawValue:)) }
    }
}
