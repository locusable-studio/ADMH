import Foundation

enum ContextTokens {
    private static let pieces = try! NSRegularExpression(pattern: #"[^\r\n\p{L}\p{N}]?[\p{Lu}\p{Lt}\p{Lm}\p{Lo}\p{M}]*[\p{Ll}\p{Lm}\p{Lo}\p{M}]+(?i:'s|'t|'re|'ve|'m|'ll|'d)?|[^\r\n\p{L}\p{N}]?[\p{Lu}\p{Lt}\p{Lm}\p{Lo}\p{M}]+[\p{Ll}\p{Lm}\p{Lo}\p{M}]*(?i:'s|'t|'re|'ve|'m|'ll|'d)?|\p{N}{1,3}| ?[^\s\p{L}\p{N}]+[\r\n/]*|\s*[\r\n]+|\s+(?!\S)|\s+"#)
    private static let ranks: [Data: Int] = {
        guard let url = Bundle.main.url(forResource: "o200k_base", withExtension: "tiktoken"),
              let source = try? String(contentsOf: url, encoding: .utf8) else { return [:] }
        var result: [Data: Int] = [:]
        result.reserveCapacity(200000)
        for line in source.split(separator: "\n") {
            let parts = line.split(separator: " ")
            if parts.count == 2, let bytes = Data(base64Encoded: String(parts[0])), let rank = Int(parts[1]) { result[bytes] = rank }
        }
        return result
    }()

    static func count(_ text: String) -> Int {
        var count = 0
        let source = text as NSString
        pieces.enumerateMatches(in: text, range: NSRange(location: 0, length: source.length)) { match, _, _ in
            if let match { count += countPiece(Data(source.substring(with: match.range).utf8)) }
        }
        return count
    }

    private static func countPiece(_ data: Data) -> Int {
        if ranks[data] != nil { return 1 }
        let size = data.count
        guard size > 1, !ranks.isEmpty else { return size }
        var next = (1...size).map { $0 }
        var prev = (0..<size).map { $0 - 1 }
        typealias Merge = (rank: Int, left: Int, right: Int, end: Int)
        var heap: [Merge] = []
        func earlier(_ a: Merge, _ b: Merge) -> Bool { (a.rank, a.left) < (b.rank, b.left) }
        func enqueue(_ left: Int) {
            guard left >= 0, next[left] < size else { return }
            let right = next[left], end = next[right]
            guard let rank = ranks[data.subdata(in: left..<end)] else { return }
            heap.append((rank, left, right, end))
            var i = heap.count - 1
            while i > 0 {
                let parent = (i - 1) / 2
                if !earlier(heap[i], heap[parent]) { break }
                heap.swapAt(i, parent); i = parent
            }
        }
        for i in 0..<size { enqueue(i) }
        var count = size
        while !heap.isEmpty {
            let item = heap[0]
            heap.swapAt(0, heap.count - 1)
            heap.removeLast()
            var i = 0
            while 2 * i + 1 < heap.count {
                var child = 2 * i + 1
                if child + 1 < heap.count && earlier(heap[child + 1], heap[child]) { child += 1 }
                if !earlier(heap[child], heap[i]) { break }
                heap.swapAt(child, i); i = child
            }
            guard prev[item.left] != -2, next[item.left] == item.right, next[item.right] == item.end else { continue }
            next[item.left] = item.end
            prev[item.right] = -2
            if item.end < size { prev[item.end] = item.left }
            count -= 1
            enqueue(prev[item.left]); enqueue(item.left)
        }
        return count
    }
}
