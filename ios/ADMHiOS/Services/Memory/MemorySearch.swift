import Foundation


actor MemorySearch {


    func evidence(for question: String, memories: [Memory], reports: [MemoryReport], history: [ModelMessage], batches: [RecallBatch]) -> String {
        let rows = memories.compactMap(MemoryDisplayFilter.evidence).map { ("原文", $0.date.formatted() + " " + $0.transcript) } +
            reports.map { ("主题", $0.title + " " + $0.summary) } +
            batches.flatMap { $0.cards.map { ("回忆", $0.title + " " + $0.detail) } } +
            history.map { ("历史对话", $0.content) }
        return rank(question, values:rows.map { $0.1 }).prefix(35).map { String((rows[$0].0 + " " + rows[$0].1).prefix(1000)) }.joined(separator:"\n")
    }

    func rank(_ question: String, values: [String]) -> [Int] {
        let query = question.trimmingCharacters(in:.whitespacesAndNewlines).lowercased()
        guard !query.isEmpty else { return Array(values.indices) }
        var terms = Set<String>()
        for match in query.matches(of: /[\p{L}\p{N}]+/) {
            let word = String(match.output)
            terms.insert(word)
            let characters = Array(word)
            let han = characters.filter { $0 >= "一" && $0 <= "鿿" }
            if !han.isEmpty {
                terms.formUnion(han.map(String.init))
                for (a,b) in zip(characters,characters.dropFirst()) { terms.insert(String(a)+String(b)) }
            }
        }
        let vector = EmbeddingModel.installed ? EmbeddingModel.vector(question,fullContent:false) : nil
        var lexical: [(Int,Double)] = [], semantic: [(Int,Double)] = []
        for (i,value) in values.enumerated() {
            if Task.isCancelled { break }
            let text = value.lowercased()
            let hits = terms.filter(text.contains).count + (text.contains(query) ? 1000 : 0)
            if hits > 0 { lexical.append((i,Double(hits))) }
            if let vector, let candidate = EmbeddingModel.vector(value,fullContent:true), candidate.count == vector.count {
                var dot = 0.0, a = 0.0, b = 0.0
                for j in vector.indices { dot += vector[j]*candidate[j]; a += vector[j]*vector[j]; b += candidate[j]*candidate[j] }
                if dot > 0 && a*b > 0 { semantic.append((i,dot/sqrt(a*b))) }
            }
        }
        var scores: [Int:Double] = [:], insertion: [Int:Int] = [:]
        for candidates in [lexical,semantic] {
            for (rank,candidate) in candidates.sorted(by:{ $0.1 == $1.1 ? $0.0 < $1.0 : $0.1 > $1.1 }).enumerated() {
                if insertion[candidate.0] == nil { insertion[candidate.0] = insertion.count }
                scores[candidate.0,default:0] += 1 / Double(61+rank)
            }
        }
        return scores.keys.sorted { scores[$0] == scores[$1] ? insertion[$0]! < insertion[$1]! : scores[$0]! > scores[$1]! }
    }
}
