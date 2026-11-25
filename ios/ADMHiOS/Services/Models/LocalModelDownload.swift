import CryptoKit
import Foundation
import Observation

struct ModelAsset {
    let file: URL
    let source: URL
    var downloadURLs: [URL] {
        guard source.host == "huggingface.co", var mirror = URLComponents(url: source, resolvingAgainstBaseURL: false) else { return [source] }
        mirror.host = "hf-mirror.com"
        return [source] + [mirror.url].compactMap { $0 }
    }

    let bytes: Int64
    let checksum: String

    init(_ file: URL, _ source: String, _ bytes: Int64, _ checksum: String) {
        self.file = file
        self.source = URL(string: source)!
        self.bytes = bytes
        self.checksum = checksum
    }
}

enum LocalModel: Int, Hashable {
    case embedding, speaker
    var name: String {
        switch self { case .embedding: "MiniLM"; case .speaker: "CAMPPlus · Pyannote" }
    }
    var purpose: String {
        switch self {
        case .embedding: "按含义查找记忆，即使用词不同也能找到相关内容。"
        case .speaker: "区分录音中的说话人，录入声纹后可识别自己的声音。"
        }
    }
    var assets: [ModelAsset] {
        switch self { case .embedding: EmbeddingModel.assets; case .speaker: SpeakerProfile.assets }
    }
    var installed: Bool {
        switch self { case .embedding: EmbeddingModel.installed; case .speaker: SpeakerProfile.installed }
    }
}

private final class TransferDelegate: NSObject, URLSessionDownloadDelegate, @unchecked Sendable {
    private let destination: URL
    private let written: @Sendable (Int64) -> Void
    private let result: AsyncThrowingStream<HTTPURLResponse, Error>.Continuation

    init(destination: URL, written: @escaping @Sendable (Int64) -> Void, result: AsyncThrowingStream<HTTPURLResponse, Error>.Continuation) {
        self.destination = destination
        self.written = written
        self.result = result
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        var redirected = request
        redirected.setValue(task.originalRequest?.value(forHTTPHeaderField: "Range"), forHTTPHeaderField: "Range")
        completionHandler(redirected)
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        do {
            guard let response = downloadTask.response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
            guard [200, 206].contains(response.statusCode) else {
                throw NSError(domain: "ADMH.ModelDownload.HTTP", code: response.statusCode,
                              userInfo: [NSLocalizedDescriptionKey: "HTTP \(response.statusCode) · \(response.url?.host ?? "")"])
            }
            try FileManager.default.moveItem(at: location, to: destination)
            result.yield(response)
            result.finish()
        } catch { result.finish(throwing: error) }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        if let error { result.finish(throwing: error) }
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64, totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) { written(totalBytesWritten) }

    static func fetch(_ url: URL, to file: URL, range: Range<Int64>? = nil, written: @escaping @Sendable (Int64) -> Void) async throws -> HTTPURLResponse {
        let (events, result) = AsyncThrowingStream<HTTPURLResponse, Error>.makeStream()
        let delegate = TransferDelegate(destination: file, written: written, result: result)
        let session = URLSession(configuration: .ephemeral, delegate: delegate, delegateQueue: nil)
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 30)
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        if let range { request.setValue("bytes=\(range.lowerBound)-\(range.upperBound - 1)", forHTTPHeaderField: "Range") }
        let task = session.downloadTask(with: request)
        defer { session.finishTasksAndInvalidate() }
        return try await withTaskCancellationHandler {
            try Task.checkCancellation()
            task.resume()
            for try await response in events { return response }
            try Task.checkCancellation()
            throw URLError(.badServerResponse)
        } onCancel: { task.cancel() }
    }

}

@MainActor @Observable
final class LocalModelDownload {
    enum Phase { case available, downloading, verifying, ready, failed(String) }
    private static let downloads = Dictionary(uniqueKeysWithValues: [LocalModel.embedding, .speaker].map { ($0, LocalModelDownload($0)) })
    static func shared(_ model: LocalModel) -> LocalModelDownload { downloads[model]! }
    let model: LocalModel
    let total: Int64
    private(set) var received: Int64 = 0
    private(set) var phase: Phase
    private var task: Task<Void, Never>?
    private var transfer: UUID?

    private let assets: [ModelAsset]

    init(_ model: LocalModel, assets: [ModelAsset]? = nil) {
        self.model = model
        self.assets = assets ?? model.assets
        total = self.assets.reduce(0) { $0 + $1.bytes }
        phase = assets == nil && model.installed ? .ready : .available
    }

    func cancel() { task?.cancel() }
    func start() {
        guard task == nil else { return }
        phase = .downloading
        received = 0
        task = Task {
            defer { task = nil; transfer = nil }
            do {
                let assets = self.assets
                var completed: Int64 = 0
                for asset in assets {
                    try Task.checkCancellation()
                    if try await Self.verified(asset.file, asset: asset) {
                        completed += asset.bytes
                        received = completed
                        continue
                    }
                    let file = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
                    defer { try? FileManager.default.removeItem(at: file) }
                    let urls = asset.downloadURLs
                    for (index, url) in urls.enumerated() {
                        try Task.checkCancellation()
                        let id = UUID(), base = completed
                        transfer = id
                        received = base
                        phase = .downloading
                        do {
                            try await Self.fetch(asset, url: url, to: file) { count in
                                Task { @MainActor in
                                    guard self.transfer == id else { return }
                                    self.received = max(self.received, base + min(count, asset.bytes))
                                }
                            }
                            transfer = nil
                            try Task.checkCancellation()
                            phase = .verifying
                            guard try await Self.verified(file, asset: asset) else { throw CocoaError(.fileReadCorruptFile) }
                            received = base + asset.bytes
                            break
                        } catch {
                            transfer = nil
                            try Task.checkCancellation()
                            let failure = error as NSError
                            guard index + 1 < urls.count,
                                  failure.domain == NSURLErrorDomain || failure.domain == "ADMH.ModelDownload.HTTP" || failure.code == CocoaError.fileReadCorruptFile.rawValue
                            else { throw error }
                            if failure.domain == NSCocoaErrorDomain, FileManager.default.fileExists(atPath: file.path) { try FileManager.default.removeItem(at: file) }
                        }
                    }
                    try Task.checkCancellation()
                    try FileManager.default.createDirectory(at: asset.file.deletingLastPathComponent(), withIntermediateDirectories: true)
                    try Data(contentsOf: file, options: .mappedIfSafe).write(to: asset.file, options: .atomic)
                    completed += asset.bytes
                }
                phase = .ready
            } catch { phase = Task.isCancelled ? .available : .failed(error.localizedDescription) }
        }
    }

    nonisolated private static func fetch(_ asset: ModelAsset, url: URL, to file: URL,
                                         written: @escaping @Sendable (Int64) -> Void) async throws {
        guard asset.source.host == "huggingface.co" else {
            _ = try await TransferDelegate.fetch(url, to: file, written: written)
            return
        }
        // Keep verified byte ranges when a large CDN transfer loses its connection.
        if !FileManager.default.fileExists(atPath: file.path) {
            try Data().write(to: file)
        }
        let output = try FileHandle(forWritingTo: file)
        defer { try? output.close() }
        var offset = Int64(try output.seekToEnd())
        while offset < asset.bytes {
            try Task.checkCancellation()
            let start = offset
            let end = min(start + 4 * 1024 * 1024, asset.bytes)
            let part = file.deletingLastPathComponent().appending(path: UUID().uuidString)
            defer { try? FileManager.default.removeItem(at: part) }
            let response = try await fetchPart(url, to: part, range: start..<end) { written(start + $0) }
            let data = try Data(contentsOf: part, options: .mappedIfSafe)
            if response.statusCode == 200 {
                guard data.count == asset.bytes else { throw URLError(.badServerResponse) }
                try output.truncate(atOffset: 0)
                try output.write(contentsOf: data)
                return
            }
            guard response.value(forHTTPHeaderField: "Content-Range") == "bytes \(start)-\(end - 1)/\(asset.bytes)",
                  data.count == end - start else { throw URLError(.badServerResponse) }
            try output.write(contentsOf: data)
            offset = end
        }
    }

    nonisolated private static func fetchPart(_ url: URL, to part: URL, range: Range<Int64>,
                                             written: @escaping @Sendable (Int64) -> Void) async throws -> HTTPURLResponse {
        for attempt in 0..<3 {
            do { return try await TransferDelegate.fetch(url, to: part, range: range, written: written) }
            catch let error as URLError where [.networkConnectionLost, .timedOut, .cannotConnectToHost].contains(error.code) && attempt < 2 {
                try await Task.sleep(for: .seconds(attempt + 1))
            }
        }
        throw URLError(.networkConnectionLost)
    }

    nonisolated private static func verified(_ file: URL, asset: ModelAsset) async throws -> Bool {
        guard (try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize) == Int(asset.bytes) else { return false }
        let data = try Data(contentsOf: file, options: .mappedIfSafe)
        return SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() == asset.checksum
    }
}
