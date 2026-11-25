import Foundation
import CoreFoundation
import CryptoKit

enum AndroidMemoryTask {
    typealias Object = [String: Any]
    static let description = "提交完整结果。校验成功后写入并结束任务。"
    static let invalid = OrganizationFailure.invalid
    static let resources: Object = {
        guard let path = Bundle.main.url(forResource: "AndroidMemorySkills", withExtension: "json"),
              let data = try? Data(contentsOf: path),
              let object = try? JSONSerialization.jsonObject(with: data) as? Object else { return [:] }
        return object
    }()
    static func json(_ value: Any) throws -> String {
        String(decoding: try JSONSerialization.data(withJSONObject: value, options: [.sortedKeys]), as: UTF8.self)
    }
    static func decode<T: Decodable>(_ type: T.Type, _ value: Any) throws -> T {
        try JSONDecoder().decode(type, from: JSONSerialization.data(withJSONObject: value))
    }
    static func object(_ fields: Object, required: [String]? = nil) -> Object {
        ["type":"object", "properties":fields, "required":required ?? fields.keys.sorted(), "additionalProperties":false]
    }
    static let string: Object = ["type":"string"]
    static let integer: Object = ["type":"integer"]
    static func array(_ item: Object) -> Object { ["type":"array","items":item] }

    static func check(_ value: Any, against schema: Object) throws {
        if let choices = (schema["oneOf"] ?? schema["anyOf"]) as? [Object] {
            let matches = choices.filter { (try? check(value, against: $0)) != nil }.count
            guard schema["oneOf"] == nil ? matches > 0 : matches == 1 else { throw invalid }
            return
        }
        let types = schema["type"] as? [String] ?? [schema["type"] as? String ?? ""]
        if value is NSNull, types.contains("null") { return }
        switch types.first {
        case "object":
            guard let fields = value as? Object else { throw invalid }
            let properties = schema["properties"] as? [String:Object] ?? [:]
            for key in schema["required"] as? [String] ?? [] where fields[key] == nil { throw invalid }
            for (key, field) in fields {
                if let definition = properties[key] { try check(field, against: definition) }
                else if schema["additionalProperties"] as? Bool == false { throw invalid }
            }
        case "array":
            guard let items = value as? [Any], let item = schema["items"] as? Object,
                  items.count >= schema["minItems"] as? Int ?? 0,
                  items.count <= schema["maxItems"] as? Int ?? Int.max else { throw invalid }
            for element in items { try check(element, against: item) }
        case "string":
            guard let string = value as? String, string.utf16.count >= schema["minLength"] as? Int ?? 0,
                  string.utf16.count <= schema["maxLength"] as? Int ?? Int.max else { throw invalid }
            if let allowed = schema["enum"] as? [String], !allowed.contains(string) { throw invalid }
        case "integer":
            guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
                  number.doubleValue.isFinite, number.doubleValue.rounded() == number.doubleValue,
                  number.doubleValue >= schema["minimum"] as? Double ?? -.infinity,
                  number.doubleValue <= schema["maximum"] as? Double ?? .infinity else { throw invalid }
        case "boolean":
            guard let number = value as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() else { throw invalid }
        default: throw invalid
        }
    }

    static func source(_ row: Memory) -> Object {
        let onset = Int64(row.date.timeIntervalSince1970 * 1000)
        let end = row.parts?.map(\.end).max() ?? 0
        let turns = row.speakers ?? []
        let duration = max(Float(end), turns.map(\.end).max() ?? 0)
        let selfTurns = turns.filter(\.isSelf)
        let coverage = duration > 0 ? min(1,selfTurns.reduce(0) { $0 + max(0,$1.end - $1.start) } / duration) : 0
        let mine = coverage > 0.35
        let other = !turns.isEmpty && duration > 0 && turns.filter { !$0.isSelf }.reduce(Float(0)) { $0 + max(0,$1.end - $1.start) } >= duration * 0.8
        var speaker: Object = ["id":mine ? "my-voiceprint" as Any : NSNull(),"status":mine ? "matched" : other ? "other" : row.speakers == nil ? "disabled" : "unidentified",
                               "score":(mine ? selfTurns : turns).compactMap(\.score).min() ?? 0,"is_self":mine,"name":mine ? String(localized:"我") as Any : NSNull()]
        if !turns.isEmpty { speaker["self_coverage"] = coverage }
        return ["id":row.id.uuidString,"session_id":row.sessionID?.uuidString ?? "","started_at":onset,"ended_at":onset + Int64(end * 1000),"text":row.transcript,"truncated":false,"speaker":speaker]
    }

    static func run<T>(_ name: String, schema: Object, inputs: [Any], config: ModelSettings,
                       context: Object = [:], sources: [Memory] = [], validate: (Object) throws -> T) async throws -> T {
        let fixed = name != "extract_memories"
        let language = Locale.preferredLanguages.first?.hasPrefix("zh") == true ? "zh" : "en"
        guard let template = resources[language + (fixed ? "Fixed" : "Context")] as? String,
              let skill = resources[name] as? String else { throw invalid }
        var rules = "【" + name + "】\n" + skill.replacingOccurrences(of: "__ZONE__", with: TimeZone.current.identifier)
        if !fixed, let time = resources["resolve_datetime"] as? String { rules += "\n\n【resolve_datetime】\n" + time }
        let instructions = template.replacingOccurrences(of: "__TOOL__", with: name).replacingOccurrences(of: "__RULES__", with: rules)
        let original: [Object] = try inputs.map { ["role":"user","content":try json($0)] }
        var events = original
        let journal = "processing." + name
        let durable = config.session === URLSession.shared
        let signature = try json(["model":config.model, "address":config.address, "rules":instructions, "input":original, "context":context, "schema":schema])
        let digest = SHA256.hash(data:Data(signature.utf8)).map { String(format:"%02x",$0) }.joined()
        var pendingOutput: [Object]?
        var nextCall = 0
        var attempts = 0
        func save(_ proposal: Object? = nil) throws {
            guard durable else { return }
            var entry: Object = ["digest":digest, "events":events, "attempts":attempts]
            entry["pendingOutput"] = pendingOutput
            entry["nextCall"] = nextCall
            entry["proposal"] = proposal
            try JournalDatabase.shared.get().set(JSONSerialization.data(withJSONObject: entry), for: journal)
        }
        if durable, let data = try JournalDatabase.shared.get().data(journal) {
            let entry = try JSONSerialization.jsonObject(with: data) as? Object
            if entry?["digest"] as? String == digest {
                if let proposal = entry?["proposal"] as? Object { try check(proposal, against:schema); return try validate(proposal) }
                events = entry?["events"] as? [Object] ?? original
                pendingOutput = entry?["pendingOutput"] as? [Object]
                nextCall = entry?["nextCall"] as? Int ?? 0
                attempts = entry?["attempts"] as? Int ?? 0
            }
        }
        func tool(_ id: String, _ parameters: Object, _ description: String) -> Object {
            ["type":"function","name":id,"parameters":parameters,"description":description,"strict":false]
        }
        var tools = [tool(name, schema, description)]
        if !fixed {
            tools += [tool("read_context", object(["section":string,"offset":integer,"limit":["type":"integer","minimum":1000,"maximum":8000]], required:["section"]), "按名称分页读取任务上下文。"),
                      tool("read_session", object(["event":integer,"offset":integer,"limit":integer], required:["event"]), "按日志位置分页读取会话原文。"),
                      tool("search_sources", object(["query":string,"offset":integer], required:["query"]), ""),
                      tool("read_source", object(["id":string,"offset":integer], required:["id"]), "")]
        }
        var failure: Error = invalid
        while pendingOutput != nil || attempts < 3 {
            try Task.checkCancellation()
            if pendingOutput == nil {
                var input = events
                if !fixed && !context.isEmpty { input.append(["role":"system","content":"可读取的上下文：" + context.keys.sorted().joined(separator:", ")]) }
                let body: Object = ["model":config.model,"instructions":instructions,"input":input,"tools":tools,"store":false,
                                   "tool_choice":"required","parallel_tool_calls":false,"max_output_tokens":8192,"include":["reasoning.encrypted_content"]]
                attempts += 1
                try save()
                let data: Data
                do { data = try await config.perform(body: JSONSerialization.data(withJSONObject: body)) }
                catch {
                    attempts -= 1
                    try save()
                    throw error
                }
                await UsageLog.shared.record(data, purpose: "background:" + name)
                guard let output = (try JSONSerialization.jsonObject(with: data) as? Object)?["output"] as? [Object] else { throw invalid }
                if fixed { events = original }
                events += output
                pendingOutput = output
                nextCall = 0
                try save()
            }
            let calls = (pendingOutput ?? []).filter { $0["type"] as? String == "function_call" }
            if calls.isEmpty {
                events.append(["role":"system","content":"文字不能代替工具执行。使用当前任务声明的工具继续；只有获得真实结果后才能结束。"])
            }
            guard (0...calls.count).contains(nextCall) else { throw invalid }
            for index in nextCall..<calls.count {
                try Task.checkCancellation()
                let call = calls[index]
                guard let id = call["call_id"] as? String, let command = call["name"] as? String else { throw invalid }
                let feedback: Object
                do {
                    guard let raw = call["arguments"] as? String, let args = try JSONSerialization.jsonObject(with: Data(raw.utf8)) as? Object else { throw invalid }
                    guard let definition = tools.first(where: { $0["name"] as? String == command })?["parameters"] as? Object else { throw invalid }
                    try check(args, against: definition)
                    if command == name {
                        let result = try validate(args)
                        try save(args)
                        return result
                    }
                    guard !fixed else { throw invalid }
                    let offset = args["offset"] as? Int ?? 0
                    guard offset >= 0 else { throw invalid }
                    switch command {
                    case "search_sources":
                        guard let q = args["query"] as? String else { throw invalid }
                        let hits = sources.compactMap(MemoryDisplayFilter.evidence).filter { q.isEmpty || $0.transcript.localizedCaseInsensitiveContains(q) }.sorted { $0.date > $1.date }.dropFirst(offset)
                        feedback = ["sources": hits.prefix(10).map(ConversationQuery.snippet),"has_more":hits.count > 10,"next_offset":offset + min(hits.count, 10)]
                    case "read_source":
                        guard let row = sources.first(where: { $0.id.uuidString == args["id"] as? String }), offset <= row.transcript.utf16.count else { throw invalid }
                        var page = source(row)
                        let original = row.transcript as NSString
                        let end = min(original.length, offset+12000)
                        let text = original.substring(with:NSRange(location:offset,length:end-offset))
                        page["truncated"] = end < original.length
                        page["text"] = text
                        page["offset"] = offset
                        page["next_offset"] = end
                        page["has_more"] = end < original.length
                        feedback = page
                    case "read_session":
                        guard let index = args["event"] as? Int else { throw invalid }
                        let page = try ConversationSession.page(events,index:index,offset:offset,limit:args["limit"] as? Int ?? 4000)
                        guard let object = try JSONSerialization.jsonObject(with:Data(page.utf8)) as? Object else { throw invalid }
                        feedback = object
                    case "read_context":
                        guard let section = args["section"] as? String, let value = context[section] else { throw invalid }
                        let text = try (value as? String ?? json(value)) as NSString
                        let limit = args["limit"] as? Int ?? 4000
                        guard (1000...8000).contains(limit), offset <= text.length else { throw invalid }
                        let end = min(text.length,offset + limit)
                        feedback = ["section":section,"content":text.substring(with:NSRange(location:offset,length:end-offset)),
                                    "offset":offset,"next_offset":end,"has_more":end < text.length]
                    default: throw invalid
                    }
                } catch { failure = error; feedback = ["error":error.localizedDescription] }
                events.append(["type":"function_call_output","call_id":id,"output":try json(feedback)])
                nextCall = index + 1
                try save()
            }
            pendingOutput = nil
            nextCall = 0
            try save()
        }
        if durable { try JournalDatabase.shared.get().set(nil, for: journal) }
        throw failure
    }
}
