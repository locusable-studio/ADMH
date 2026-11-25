import EventSource
import Foundation
import Observation
import Security

struct ModelSettings {
    var session: URLSession = .shared
    var address: String
    var model: String
    var key: String

    static var saved: Self {
        let defaults = UserDefaults.standard
        return Self(address: defaults.string(forKey: "modelAddress") ?? "https://api.openai.com/v1",
                    model: defaults.string(forKey: "modelName") ?? "", key: ModelSecret.load())
    }

    func save() throws {
        _ = try endpoint()
        try ModelSecret.save(key)
        UserDefaults.standard.set(address, forKey: "modelAddress")
        UserDefaults.standard.set(model, forKey: "modelName")
    }

    func endpoint() throws -> URL {
        guard var parts = URLComponents(string: address.trimmingCharacters(in: .whitespacesAndNewlines)),
              parts.scheme == "https", let host = parts.host, !host.isEmpty,
              parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil,
              !model.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !key.isEmpty, !key.contains(where: \.isNewline) else { throw ModelError.configuration }
        let base = parts.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if !base.hasSuffix("/responses"), base != "responses" {
            parts.path = base.isEmpty ? (host == "api.deepseek.com" ? "/responses" : "/v1/responses") : "/\(base)/responses"
        }
        guard let url = parts.url else { throw ModelError.configuration }
        return url
    }

    func response(_ input: [ModelMessage], instructions: String, purpose: String = "主题") async throws -> String {
        let body = try JSONEncoder().encode(ModelRequest(model: model, instructions: instructions, input: input.map { ["role": $0.role, "content": $0.content] }))
        let data: Data
        do { data = try await perform(body: body); await UsageLog.shared.record(data, purpose: purpose) } catch { await UsageLog.shared.record(nil, purpose: purpose); throw error }
        let result = try JSONDecoder().decode(ModelResponse.self, from: data)
        let text = result.output.flatMap { $0.content ?? [] }
            .filter { $0.type == "output_text" }.compactMap(\.text).joined(separator: "\n")
        guard !text.isEmpty else { throw ModelError.empty }
        return text
    }
    private func request(body: Data) throws -> URLRequest {
        var request = URLRequest(url: try endpoint())
        request.httpMethod = "POST"
        request.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = body
        return request
    }

    func perform(body: Data) async throws -> Data {
        let (data, response) = try await session.data(for: try request(body: body))
        guard let http = response as? HTTPURLResponse, 200..<300 ~= http.statusCode else {
            if let body = try? JSONSerialization.jsonObject(with: data) as? [String:Any],
               (body["error"] as? [String:Any])?["code"] as? String == "context_length_exceeded" { throw ModelError.contextLimit }
            throw ModelError.http((response as? HTTPURLResponse)?.statusCode ?? 0)
        }
        return data
    }
}

private struct ModelRequest: Encodable {
    let model: String
    let instructions: String
    let input: [[String: String]]
    let store = false
}

private struct ModelResponse: Decodable {
    struct Item: Decodable {
        struct Content: Decodable {
            let type: String
            let text: String?
        }
        let content: [Content]?
    }
    let output: [Item]
}

struct ProcessEvent: Codable {
    enum Kind: String, Codable { case reasoning, tool }
    let kind: Kind
    var text: String
    var tool: String?
    var status: String?
    var resultCount: Int?
}

struct ModelMessage: Codable, Identifiable {
    var id = UUID()
    var date: Date? = .now
    var reasoningSummary: String?
    var toolSteps: [String]?
    var process: [ProcessEvent]?
    var processEvents: [ProcessEvent] {
        process ?? ([reasoningSummary].compactMap { $0 }.map { ProcessEvent(kind: .reasoning, text: $0) } +
            (toolSteps ?? []).map { ProcessEvent(kind: .tool, text: $0) })
    }
    let role: String
    let content: String

    enum CodingKeys: String, CodingKey { case id, date, reasoningSummary, toolSteps, process, role, content }
}

enum ModelError: LocalizedError {
    case configuration, credential, http(Int), contextLimit, empty

    var errorDescription: String? {
        switch self {
        case .configuration: String(localized: "请填写 HTTPS 服务地址、模型名称和 API 密钥。")
        case .credential: String(localized: "无法写入系统钥匙串。")
        case .contextLimit: String(localized: "输入超过模型上下文长度。")
        case let .http(status): String(localized: "模型服务返回 HTTP \(status)。")
        case .empty: String(localized: "模型没有返回内容。")
        }
    }
}

private enum ModelSecret {
    static let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "com.locusable.admh.model",
        kSecAttrAccount as String: "api-key"
    ]

    static func load() -> String {
        var request = query
        request[kSecReturnData as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(request as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return "" }
        return String(decoding: data, as: UTF8.self)
    }

    static func save(_ value: String) throws {
        let attributes = [kSecValueData as String: Data(value.utf8)]
        let status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            var item = query.merging(attributes) { _, new in new }
            item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            guard SecItemAdd(item as CFDictionary, nil) == errSecSuccess else { throw ModelError.credential }
        } else if status != errSecSuccess {
            throw ModelError.credential
        }
    }
}

extension ModelSettings {
    func streamTurn(_ body: [String: Any], onTool: @MainActor (String, String) -> Void = { _, _ in }, update: @MainActor (String, String) -> Void) async throws -> Data {
        var body = body
        body["stream"] = true
        let request = try request(body: JSONSerialization.data(withJSONObject: body))
        do {
            let (bytes, response) = try await session.bytes(for: request)
            guard let http = response as? HTTPURLResponse, 200..<300 ~= http.statusCode else {
                var payload = Data()
                for try await byte in bytes.prefix(32768) { payload.append(byte) }
                if let value = try? JSONSerialization.jsonObject(with:payload) as? [String:Any],
                   (value["error"] as? [String:Any])?["code"] as? String == "context_length_exceeded" { throw ModelError.contextLimit }
                throw ModelError.http((response as? HTTPURLResponse)?.statusCode ?? 0)
            }
            if http.mimeType == "application/json" {
                var data = Data()
                for try await byte in bytes { data.append(byte) }
                await UsageLog.shared.record(data, purpose: "对话")
                return data
            }
            for try await frame in bytes.events {
                try Task.checkCancellation()
                let payload = frame.data
                if payload == "[DONE]" { break }
                guard let event = try JSONSerialization.jsonObject(with: Data(payload.utf8)) as? [String: Any],
                      let type = event["type"] as? String else { continue }
                switch type {
                case "response.output_item.added", "response.output_item.done":
                    if let item = event["item"] as? [String: Any], item["type"] as? String == "function_call",
                       let id = item["call_id"] as? String, let name = item["name"] as? String, !name.isEmpty {
                        await onTool(id, name)
                    }
                case "response.output_text.delta", "response.reasoning_summary_text.delta":
                    if let delta = event["delta"] as? String { await update(type, delta) }
                case "response.completed", "response.incomplete":
                    guard let result = event["response"] as? [String: Any] else { throw ModelError.empty }
                    let data = try JSONSerialization.data(withJSONObject: result)
                    await UsageLog.shared.record(data, purpose: "对话")
                    return data
                case "error", "response.failed":
                    throw ModelError.empty
                default: continue
                }
            }
            throw ModelError.empty
        } catch {
            await UsageLog.shared.record(nil, purpose: "对话")
            throw error
        }
    }
}
