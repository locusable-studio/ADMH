import Foundation

enum CardKind: String, CaseIterable, Codable {
    case note, todo, item, ledger, measurement

    init(category: String) {
        switch category.lowercased() {
        case "todo", "待办", "任务": self = .todo
        case "item", "items", "物品", "物品位置": self = .item
        case "ledger", "收支", "账本": self = .ledger
        case "measurement", "测量", "数值": self = .measurement
        default: self = .note
        }
    }
    var title: String {
        switch self { case .note: String(localized: "笔记"); case .todo: String(localized: "待办"); case .item: String(localized: "物品"); case .ledger: String(localized: "收支"); case .measurement: String(localized: "测量") }
    }
}

struct LedgerEntry: Equatable, Codable {
    var amount: String
    var direction: String
    var currency: String
    var people: [String]
    var items: [String]
    var amountText: String

    func matches(_ evidence: String) -> Bool {
        guard ["income", "expense"].contains(direction), Locale.commonISOCurrencyCodes.contains(currency),
              amount.range(of: #"^[0-9]{1,12}(\.[0-9]{1,2})?$"#, options: .regularExpression) != nil,
              let value = Decimal(string: amount), value > 0,
              !amountText.isEmpty, evidence.contains(amountText),
              (people + items).allSatisfy({ !$0.isEmpty && evidence.contains($0) }) else { return false }
        let scanner = Scanner(string: amountText.replacingOccurrences(of: ",", with: ""))
        _ = scanner.scanUpToCharacters(from: .decimalDigits)
        return scanner.scanDecimal() == value
    }

    var formatted: String {
        guard let value = Decimal(string: amount) else { return amount }
        return (direction == "expense" ? "−" : "+") + value.formatted(.currency(code: currency))
    }
}

struct ItemLocation: Codable, Hashable {
    var name: String
    var location: String
    func matches(_ evidence: String) -> Bool {
        (1...200).contains(name.count) && location.count <= 400 && evidence.contains(name) && (location.isEmpty || evidence.contains(location))
    }
}

struct MeasurementEntry: Equatable, Codable {
    var metric: String
    var value: String
    var unit: String
    func matches(_ evidence: String) -> Bool {
        guard (1...60).contains(metric.count), (1...32).contains(value.count), unit.count <= 24,
              value.range(of: #"^(?:[+−\-负負]|零下)?(?:[0-9０-９]+(?:[.．][0-9０-９]+)?[百千万萬亿億]?|[零〇一二两兩三四五六七八九十百千万萬亿億]+(?:[点點][零〇一二两兩三四五六七八九]+)?)$"#, options: .regularExpression) != nil else { return false }
        let pattern = #"(?<![0-9０-９.+−\-负負])"# + NSRegularExpression.escapedPattern(for: value) + #"\s*"# + NSRegularExpression.escapedPattern(for: unit) + #"(?![0-9０-９]|[,.．][0-9０-９]|元|美元|块钱|\p{Sc})"#
        return evidence.range(of: pattern, options: .regularExpression) != nil
    }
}
