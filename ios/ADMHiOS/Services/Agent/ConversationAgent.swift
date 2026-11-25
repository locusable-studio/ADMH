import Foundation

struct CardProposal: Equatable, Codable, Identifiable {
    var id = UUID()
    let date: Date
    let index: Int
    let original: Recall?
    let replacement: Recall?
}

struct Clarification: Codable, Identifiable {
    var id = UUID()
    let question: String
    let options: [String]
    var questions: [Question]?
    struct Question: Codable {
        let question: String
        let detail: String?
        let options: [String]?
        let multiple: Bool?
    }
}
enum ConversationResult: Codable { case edits(EditRequest), answer(String), confirmation(CardProposal), clarify(Clarification) }

@MainActor
struct ConversationAgent {
    let config: ModelSettings
    let search: MemorySearch
    let memories: [Memory]
    let reports: [MemoryReport]
    let batches: [RecallBatch]
    let history: [ModelMessage]
    let preference: String
    var records: [ChangeRecord] = []

    var database: JournalDatabase?
    var traceService: String { config.address + "\n" + config.model + "\nfiltered-transcripts-v1" }

    func run(onToolResult: @MainActor (String, String, Int?) -> Void = { _,_,_ in }, update: @MainActor (String, String) -> Void) async throws -> ConversationResult {
        let service = traceService
        var input = try ConversationSession.initialEvents(history, database: database, service: service)
        let journal = try ConversationSession.journal(history, database:database, service:service)
        let positionBase = journal.count - input.count + 1
        var traceStart = input.count
        guard let contracts = AndroidMemoryTask.resources["chatTools"] as? [[String:Any]] else { throw OrganizationFailure.invalid }
        let queries = ConversationQuery(memories: memories, reports: reports, batches: batches, history: history, preference: preference, changes:records)
        var currentWindow: [String:Int64]?
        var previousWindow: [String:Int64]?
        var rangeBasis = "default"
        var previousBasis = "default"
        var searchCalls = Set<String>()
        let rangeTools = ["search_memory","search_topics","search_notes","memory_overview","list_changes","recall_conversation"]
        for event in input {
            if event["type"] as? String == "function_call", let name = event["name"] as? String,
               rangeTools.contains(name), let id = event["call_id"] as? String { searchCalls.insert(id) }
            if event["role"] as? String == "user" { if currentWindow != nil { previousBasis = rangeBasis }; previousWindow = currentWindow ?? previousWindow; currentWindow = nil }
            if let id = event["call_id"] as? String, searchCalls.contains(id),
               let raw = event["output"] as? String, let result = try? JSONSerialization.jsonObject(with: Data(raw.utf8)) as? [String:Any],
               result["status"] as? String == "ok", result["event_position"] == nil,
               let range = result["query_range"] as? [String:Any], let a = range["after"] as? Int64, let b = range["before"] as? Int64 {
                currentWindow = ["after":a,"before":b]; rangeBasis = range["basis"] as? String ?? "default"
            }
        }
        var reads: [String:ChatCardTool.Read] = [:]
        var loadedSkills = Set<String>()
        var taskState: [String:Any] = [:]
        var activePreference = preference
        var preferenceRead = false
        var pendingOutput: [[String:Any]]?
        var checkpoint: ConversationSession.Checkpoint?
        var batchStart: Int?
        var pending: [MemoryEdit] = []
        var completed: ConversationResult?
        var round = 0
        let turn = history.last?.id.uuidString ?? ""
        if let data = try database?.data("activeTurn"),
           let stored = try JSONSerialization.jsonObject(with: data) as? [String: Any],
           stored["turn"] as? String == turn, stored["service"] as? String == service {
            guard let saved = stored["events"] as? [[String: Any]],
                  let count = stored["round"] as? Int, count >= 0 else { throw OrganizationFailure.invalid }
            if let raw = stored["completed"] { return try AndroidMemoryTask.decode(ConversationResult.self, raw) }
            batchStart = stored["batchStart"] as? Int
            if let raw = stored["pendingEdits"] { pending = try AndroidMemoryTask.decode([MemoryEdit].self, raw) }
            traceStart = stored["traceStart"] as? Int ?? traceStart
            input = saved
            preferenceRead = stored["preferenceRead"] as? Bool ?? false
            rangeBasis = stored["rangeBasis"] as? String ?? rangeBasis
            currentWindow = stored["currentWindow"] as? [String:Int64] ?? currentWindow
            previousWindow = stored["previousWindow"] as? [String:Int64] ?? previousWindow
            taskState = stored["task"] as? [String:Any] ?? [:]
            if let raw = stored["reads"] { reads = try AndroidMemoryTask.decode([String:ChatCardTool.Read].self,raw) }
            loadedSkills = Set(stored["loadedSkills"] as? [String] ?? [])
            if let value = stored["compaction"] { checkpoint = try AndroidMemoryTask.decode(ConversationSession.Checkpoint.self,value) }
            pendingOutput = stored["pendingOutput"] as? [[String:Any]]
            round = count
        }
        var displayedCalls = Set<String>()
        func showTool(_ id: String, _ name: String) {
            if !["update_task","finish","cancel_task"].contains(name), displayedCalls.insert(id).inserted { update("tool", name) }
        }
        let language = Locale.preferredLanguages.first?.hasPrefix("zh") == true ? "zh" : "en"
        guard let instructions = AndroidMemoryTask.resources[language + "Chat"] as? String,
              let skills = AndroidMemoryTask.resources["chatSkills"] as? [String: [String: String]] else { throw OrganizationFailure.invalid }
        let turnTime = ConversationQuery.localTime(ConversationQuery.milliseconds(history.last?.date ?? .now)) + "[" + TimeZone.current.identifier + "]"
        func saveCheckpoint() throws {
            if let database {
                var snapshot: [String: Any] = ["turn":turn,"service":service,"round":round,"traceStart":traceStart,"events":input,"reads":try JSONSerialization.jsonObject(with:JSONEncoder().encode(reads)),"loadedSkills":Array(loadedSkills),"preferenceRead":preferenceRead,"task":taskState,"currentWindow":currentWindow as Any,"previousWindow":previousWindow as Any]
                snapshot["rangeBasis"] = rangeBasis
                snapshot["batchStart"] = batchStart
                snapshot["pendingEdits"] = try JSONSerialization.jsonObject(with: JSONEncoder().encode(pending))
                if let completed { snapshot["completed"] = try JSONSerialization.jsonObject(with: JSONEncoder().encode(completed)) }
                snapshot["pendingOutput"] = pendingOutput
                if let checkpoint { snapshot["compaction"] = try JSONSerialization.jsonObject(with:JSONEncoder().encode(checkpoint)) }
                try database.set(JSONSerialization.data(withJSONObject: snapshot), for: "activeTurn")
            }
        }
        func finish(_ result: ConversationResult) throws -> ConversationResult {
            completed = result
            try saveCheckpoint()
            return result
        }
        if let restored = input.lastIndex(where:{ $0["type"] as? String == "function_call_output" }),
           let text = input[restored]["output"] as? String, var result = (try? JSONSerialization.jsonObject(with:Data(text.utf8))) as? [String:Any],
           result["reminderTime"] != nil, result["status"] as? String == "committed" {
            result["notifications_allowed"] = await Reminders.allowed()
            input[restored]["output"] = try AndroidMemoryTask.json(result)
        }
        var reasoningUnsupported = false
        while true {
            try saveCheckpoint()
            try Task.checkCancellation()
            let output: [[String:Any]]
            if let saved = pendingOutput { output = saved }
            else {
                round += 1
                try Task.checkCancellation()
                var requestInput = ConversationSession.surface(input,checkpoint:checkpoint,positionBase:positionBase)
                let surfaceCount = requestInput.count
                let defaultWindow = try ConversationQuery.window(["time_scope":"default"], now:history.last?.date ?? .now, current:nil, previous:nil)
                let timing = try AndroidMemoryTask.json(["turn_local_time":turnTime, "default":ConversationQuery.wireRange(defaultWindow,basis:"default"), "current":currentWindow.map { ConversationQuery.wireRange($0,basis:rangeBasis) } as Any, "previous":previousWindow.map { ConversationQuery.wireRange($0,basis:previousBasis) } as Any])
                requestInput.append(["role":"system","content":"【检索时间上下文】\n" + timing + "\n【任务状态】\n当前任务工作状态（可用 update_task 更新）：" + (try AndroidMemoryTask.json(taskState))])
                if !activePreference.isEmpty {
                    requestInput.append(["role":"user","content":try AndroidMemoryTask.json(["longTermMemory":activePreference])])
                }
                var body: [String: Any] = ["model": config.model, "store": false, "input": requestInput, "tool_choice": "auto", "max_output_tokens": 4096, "tools": contracts,
                                           "parallel_tool_calls": false, "include": ["reasoning.encrypted_content"],
                                           "instructions": instructions]
                if !reasoningUnsupported && UserDefaults.standard.bool(forKey: "chatReasoning") { body["reasoning"] = ["summary": "auto"] }
                let tail = Array(requestInput.dropFirst(surfaceCount))
                if let next = try await ConversationSession.compact(input,body:body,previous:checkpoint,overflow:false,config:config,positionBase:positionBase), next != checkpoint {
                    checkpoint = next
                    try saveCheckpoint()
                    body["input"] = ConversationSession.surface(input,checkpoint:next,positionBase:positionBase) + tail
                }
                func request(_ payload: [String:Any]) async throws -> Data {
                    do { return try await config.streamTurn(payload,onTool:showTool,update:update) }
                    catch ModelError.http(400) where payload["reasoning"] != nil {
                        reasoningUnsupported = true
                        return try await config.streamTurn(payload.filter { $0.key != "reasoning" },onTool:showTool,update:update)
                    }
                }
                let data: Data
                do { data = try await request(body) }
                catch ModelError.contextLimit {
                    guard let next = try await ConversationSession.compact(input,body:body,previous:checkpoint,overflow:true,config:config,positionBase:positionBase), next != checkpoint else { throw ModelError.contextLimit }
                    checkpoint = next
                    try saveCheckpoint()
                    body["input"] = ConversationSession.surface(input,checkpoint:next,positionBase:positionBase) + tail
                    data = try await request(body)
                }
                guard let response = try JSONSerialization.jsonObject(with: data) as? [String: Any],
                      let items = response["output"] as? [[String: Any]] else { throw ModelError.empty }
                output = items
                pendingOutput = items
                try saveCheckpoint()
            }
            if batchStart == nil {
                batchStart = input.count
                input.append(contentsOf: output)
            }
            let answered = Set(input.dropFirst((batchStart ?? 0) + output.count).compactMap { $0["call_id"] as? String })
            var answers: [String] = []
            var called = false
            for item in output {
                if item["type"] as? String == "message" {
                    let parts = item["content"] as? [[String: Any]] ?? []
                    answers += parts.compactMap { $0["text"] as? String }
                }
                guard item["type"] as? String == "function_call" else { continue }
                called = true
                try saveCheckpoint()
                try Task.checkCancellation()
                guard let name = item["name"] as? String, let callID = item["call_id"] as? String else { throw ModelError.empty }
                if answered.contains(callID) { continue }
                showTool(callID, name)
                func record(_ object: [String:Any]) throws {
                    let counts = ["memories","topics","notes","events","terms","changes","days"].compactMap { (object[$0] as? [Any])?.count }
                    onToolResult(name, object["status"] as? String ?? "ok", counts.isEmpty ? nil : counts.reduce(0,+))
                    input.append(["type":"function_call_output","call_id":callID,"output":try AndroidMemoryTask.json(object)])
                }
                let raw = (item["arguments"] as? String) ?? ""
                guard var arguments = (try? JSONSerialization.jsonObject(with: Data(raw.utf8))) as? [String: Any] else {
                    try record(ConversationQuery.failure("工具参数必须是 JSON 对象"))
                    continue
                }
                if name == "apply_changes", let changes = arguments["changes"] as? [[String: Any]],
                   changes.contains(where: { change in
                       if change["operation"] as? String == "set_reminder" || change["reminderTime"] != nil { return true }
                       guard change["operation"] as? String == "edit", change["content"] == nil, change["edits"] == nil,
                             let structured = change["structured"] as? [String: Any], structured["category"] as? String == "todo",
                             let data = structured["data"] as? [String: Any] else { return false }
                       return data["due_at"] is String
                   }) {
                    try record(ConversationQuery.failure("请使用 set_reminder 设置或更改提醒时间。先加载 resolve_datetime，用 read_note 获取当前 revision，再传入 key、id、revision 和带 UTC 偏移的 reminderTime。"))
                    continue
                }
                guard let definition = contracts.first(where: { $0["name"] as? String == name }), let params = definition["parameters"] as? [String:Any],
                      (try? AndroidMemoryTask.check(arguments,against:params)) != nil else {
                    try record(ConversationQuery.failure("工具不可用或参数不符合定义"))
                    continue
                }
                let previousRange = currentWindow, basisBeforeCall = rangeBasis
                if let key = arguments["key"] as? String, !key.isEmpty {
                    let completed = input.dropFirst(traceStart).filter { $0["type"] as? String == "function_call_output" }
                    var priorResult: [String:Any]?
                    for previous in input.dropFirst(traceStart) where previous["type"] as? String == "function_call" && previous["call_id"] as? String != callID {
                        guard let text = previous["arguments"] as? String,
                              let prior = try? JSONSerialization.jsonObject(with:Data(text.utf8)) as? [String:Any], prior["key"] as? String == key,
                              let output = completed.first(where: { $0["call_id"] as? String == previous["call_id"] as? String })?["output"] as? String,
                              let receipt = try? JSONSerialization.jsonObject(with:Data(output.utf8)) as? [String:Any],
                              receipt["status"] as? String == "committed", let change = receipt["change_id"] as? String else { continue }
                        if previous["name"] as? String == name, NSDictionary(dictionary:prior).isEqual(to:arguments) {
                            let affected = records.filter { $0.runID?.uuidString == change }
                            priorResult = ["status":"already_applied","change_id":change,"undone":!affected.isEmpty && affected.allSatisfy(\.undone)]
                        } else { priorResult = ConversationQuery.failure("该key已用于其他变更，请为新操作使用新key") }
                        break
                    }
                    if let priorResult { try record(priorResult); continue }
                }
                let ranged = rangeTools.contains(name) && !(name == "recall_conversation" && (arguments["event_position"] as? Int ?? 0) > 0)
                if ranged {
                    do {
                        let mode = arguments["time_scope"] as? String ?? (arguments["after"] != nil || arguments["before"] != nil ? "explicit" : "current")
                        let basis = mode == "current" ? (currentWindow == nil ? "default" : rangeBasis) : mode
                        currentWindow = try ConversationQuery.window(arguments, now:history.last?.date ?? .now, current:currentWindow, previous:previousWindow)
                        rangeBasis = basis
                        for (key,value) in currentWindow ?? [:] { arguments[key] = NSNumber(value:value) }
                    } catch {
                        try record(ConversationQuery.failure("时间范围无效"))
                        continue
                    }
                }
                let args = arguments.compactMapValues { $0 as? String }
                let query = (args["query"] ?? "").trimmingCharacters(in:.whitespacesAndNewlines)
                var result = "参数无效，请重新查询。"
                do {
                    switch name {
                    case "apply_changes":
                        do {
                            let edits = try ChatCardTool.changes(arguments,batches:batches,memories:memories,user:history.last?.content ?? "",reads:reads)
                            pending += edits
                            try record(["status":"awaiting_user","changes":edits.map(\.confirmationMessage)])
                            continue
                        } catch { result = try AndroidMemoryTask.json(["error":error.localizedDescription]) }
                    case "read_note","read_memory":
                        do {
                            guard let id = args["id"] else { throw OrganizationFailure.invalid }
                            var page: [String:Any]
                            if name == "read_note" {
                                let (date,_,card) = try ChatCardTool.locate(id,batches:batches)
                                page = try ChatCardTool.read(card.detail,id:id,revision:ChatCardTool.revision(card),args:arguments,reads:&reads)
                                page["archived"] = card.archived ?? false
                                page["structured"] = try ConversationQuery.structured(card)
                                page["reminder"] = ["at":card.reminderAt.map(ConversationQuery.milliseconds) as Any,"state":card.completed == true ? "completed" : card.reminderAt == nil ? "none" : "scheduled"] as [String:Any]
                                page["created_at"] = ConversationQuery.milliseconds(date)
                                page.merge(queries.modification(card)) { _, new in new }
                                page["memory_sources"] = queries.sourceMetadata(card,rows:Dictionary(uniqueKeysWithValues:memories.compactMap(MemoryDisplayFilter.evidence).map { ($0.id,$0) }))
                                page["category"] = CardKind(category:card.category).rawValue; page["title"] = card.title; page["tags"] = card.tags ?? []
                            } else {
                                guard let row = memories.first(where: { $0.id.uuidString == id }).flatMap(MemoryDisplayFilter.evidence) else { throw OrganizationFailure.invalid }
                                page = try ChatCardTool.read(row.transcript,id:"memory:"+id,revision:0,args:arguments,reads:&reads)
                                let fragment = page.removeValue(forKey:"content")
                                page.removeValue(forKey:"total_characters")
                                page.removeValue(forKey:"revision")
                                page.merge(AndroidMemoryTask.source(row)) { _, new in new }
                                page["text"] = fragment
                            }
                            result = try AndroidMemoryTask.json(page)
                        } catch { result = try AndroidMemoryTask.json(["error":error.localizedDescription]) }
                    case "change_vocabulary":
                        do {
                            let patch = try VocabularyPatch.proposal(arguments)
                            let word = args["new_term"] ?? args["term"] ?? ""
                            let term = patch.list == "highlight" ? ["term":word,"color":patch.after[word] ?? ""] : ["term":word]
                            if patch.before == patch.after { result = try AndroidMemoryTask.json(["status":"unchanged","vocabulary":patch.list,"term":term]) }
                            else if args["operation"] != "create" {
                                pending.append(.vocabulary(patch))
                                try record(["status":"awaiting_user","changes":pending.map(\.confirmationMessage)])
                                continue
                            }
                            else {
                                try patch.write()
                                result = try AndroidMemoryTask.json(["status":"saved","vocabulary":patch.list,"term":term])
                            }
                        } catch { result = try AndroidMemoryTask.json(["error":error.localizedDescription]) }
                    case "skill", "update_task":
                        do {
                            if name == "skill" {
                                guard let skill = skills[args["name"] ?? ""] else { throw OrganizationFailure.invalid }
                                loadedSkills.insert(args["name"] ?? "")
                                result = try AndroidMemoryTask.json(skill)
                            } else {
                                guard try AndroidMemoryTask.json(arguments).utf16.count <= 8000 else { throw OrganizationFailure.invalid }
                                taskState = arguments
                                result = try AndroidMemoryTask.json(["status":"ok", "task":taskState])
                            }
                        } catch { result = try AndroidMemoryTask.json(["error":error.localizedDescription]) }
                    case "search_memory":
                        guard query.utf16.count <= 300 else { break }
                        let speaker = args["speaker"]?.trimmingCharacters(in:.whitespacesAndNewlines) ?? ""
                        let rows = memories.compactMap(MemoryDisplayFilter.evidence).filter { row in
                            let time = Int64(row.date.timeIntervalSince1970*1000)
                            return time >= currentWindow?["after"] ?? 0 && time < currentWindow?["before"] ?? Int64.max &&
                                (speaker.isEmpty || (["我","self","my-voiceprint"].contains(speaker.lowercased()) && (AndroidMemoryTask.source(row)["speaker"] as? [String:Any])?["is_self"] as? Bool == true))
                        }.sorted { $0.date > $1.date }
                        let offset = arguments["offset"] as? Int ?? 0
                        guard offset >= 0 else { break }
                        let limit = arguments["limit"] as? Int ?? 10
                        guard (1...100).contains(limit), offset <= 100000 else { break }
                        let ranked = query.isEmpty ? Array(rows.indices) : await search.rank(query, values:rows.map(\.transcript))
                        let selected = ranked.dropFirst(offset)
                        let entries = selected.prefix(limit).map { index -> [String:Any] in
                            ConversationQuery.snippet(rows[index])
                        }
                        result = try AndroidMemoryTask.json(["status":"ok","memories":entries,"has_more":selected.count > limit,"next_offset":offset + entries.count])
                    case "ask_user":
                        if let group = arguments["questions"] {
                            guard arguments["question"] == nil, arguments["options"] == nil,
                                  let questions = try? AndroidMemoryTask.decode([Clarification.Question].self,group),
                                  questions.allSatisfy({ !$0.question.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty && ($0.multiple != true || $0.options != nil) && Set($0.options ?? []).count == ($0.options ?? []).count }) else { break }
                            try record(["status":"awaiting_user"])
                            return try finish(.clarify(Clarification(question:questions.map(\.question).joined(separator:"\n"), options:[], questions:questions)))
                        }
                        guard let question = args["question"]?.trimmingCharacters(in:.whitespacesAndNewlines), !question.isEmpty, question.utf16.count <= 4000 else { break }
                        let options = (arguments["options"] as? [String] ?? []).map { $0.trimmingCharacters(in:.whitespacesAndNewlines) }
                        guard options.allSatisfy({ !$0.isEmpty }), Set(options).count == options.count else { break }
                        try record(["status":"awaiting_user"])
                            return try finish(.clarify(Clarification(question: question, options: options)))
                    case "remember_preference":
                        guard preferenceRead, arguments["revision"] as? Int == (try ChatCardTool.revision(activePreference)), let text = args["text"], text.utf16.count <= 500, let quote = args["evidence"], !quote.isEmpty,
                              history.last?.role == "user", history.last?.content.contains(quote) == true else { break }
                        if UserDefaults.standard.string(forKey:"assistantPreference") ?? "" == activePreference {
                            UserDefaults.standard.set(text, forKey:"assistantPreference")
                            activePreference = text
                            result = try AndroidMemoryTask.json(["status":"saved","destination":"long_term_memory"])
                        } else {
                            activePreference = UserDefaults.standard.string(forKey:"assistantPreference") ?? ""
                            result = try AndroidMemoryTask.json(["status":"conflict","destination":"long_term_memory"])
                        }
                        preferenceRead = false
                    case "read_long_term_memory":
                        preferenceRead = true
                        result = try AndroidMemoryTask.json(["text":activePreference,"revision":ChatCardTool.revision(activePreference)])
                    case "recall_conversation":
                        let entries = input.dropFirst(traceStart).map { ConversationSession.JournalEvent(item:$0,session:journal.last?.session ?? UUID(),at:journal.last?.at ?? 0,timeBasis:"turn_or_run") }
                        let range = try currentWindow ?? ConversationQuery.window([:],now:history.last?.date ?? .now,current:nil,previous:nil)
                        result = try await ConversationSession.recall(journal + entries,args:arguments,range:range,search:search)
                    case "list_changes":
                        let offset = arguments["offset"] as? Int ?? 0
                        guard (0...100000).contains(offset) else { break }
                        let candidates = records.reversed().filter { record in
                            guard let date = record.date else { return true }
                            let time = ConversationQuery.milliseconds(date)
                            return time >= currentWindow?["after"] ?? 0 && time < currentWindow?["before"] ?? Int64.max
                        }
                        let groups = Dictionary(grouping:candidates) { $0.runID ?? $0.id }
                        var seen = Set<UUID>()
                        let keys = candidates.map { $0.runID ?? $0.id }.filter { seen.insert($0).inserted }
                        let page = keys.dropFirst(offset).prefix(100)
                        let changes: [[String:Any]] = page.compactMap { key in
                            guard let group = groups[key], let first = group.first else { return nil }
                            var notes: [[String:Any]] = [], topics: [[String:Any]] = []
                            for record in group.reversed() {
                                switch record.edit {
                                case .topic(let patch):
                                    topics.append(["topic_id":patch.before.sourceIDs.first?.uuidString as Any,"description":record.edit.confirmationMessage])
                                case .card(let patch):
                                    notes.append(["source_id":(patch.replacement ?? patch.original)?.recordID?.uuidString as Any,
                                                  "content":String((patch.replacement?.detail ?? "").prefix(200))])
                                case .vocabulary: break
                                }
                            }
                            return ["change_id":key.uuidString,"run_id":first.turnID?.uuidString as Any,"notes":notes,"topics":topics,
                                    "at":first.date.map(ConversationQuery.milliseconds) as Any,"undone":group.allSatisfy(\.undone)]
                        }
                        result = try AndroidMemoryTask.json(["status":"ok","changes":changes,"next_offset":offset+page.count,"has_more":offset+page.count<keys.count])
                    case "undo_changes":
                        let ids = (args["change_id"] ?? args["ids"] ?? "").split(separator: ",").map { UUID(uuidString: $0.trimmingCharacters(in: .whitespaces)) }
                        let groups = ids.map { id in records.reversed().filter { id != nil && ($0.id == id || $0.runID == id) && !$0.undone } }
                        let selected = groups.flatMap { $0 }
                        guard !ids.isEmpty, groups.allSatisfy({ !$0.isEmpty }), Set(selected.map(\.id)).count == selected.count else { break }
                        try record(["status":"awaiting_user","changes":selected.map { $0.edit.inverse.confirmationMessage }])
                        return try finish(.edits(EditRequest(edits: selected.map { $0.edit.inverse }, undoIDs: selected.map(\.id))))
                    case "set_reminder" where arguments["id"] != nil:
                        do {
                            guard loadedSkills.contains("resolve_datetime") else { result = try AndroidMemoryTask.json(ConversationQuery.failure("请先调用 skill 加载 resolve_datetime，再根据原话和发言时间解析提醒时间")); break }
                            guard await Reminders.allowed() else { result = try AndroidMemoryTask.json(ConversationQuery.failure(String(localized:"请在系统设置中允许 ADMH 发送提醒。"))); break }
                            var change = arguments
                            change.removeValue(forKey:"key"); change["operation"] = "set_reminder"
                            pending += try ChatCardTool.changes(["key":args["key"] ?? "", "changes":[change]],batches:batches,memories:memories,user:history.last?.content ?? "",reads:reads)
                            try record(["status":"awaiting_user","changes":pending.map(\.confirmationMessage)])
                            continue
                        } catch { result = try AndroidMemoryTask.json(["error":error.localizedDescription]) }
                    case "rename_topic", "update_topic_summary", "dissolve_topic":
                        let targets = arguments["topics"] as? [[String:Any]] ?? [arguments]
                        let selected = targets.compactMap { target -> MemoryReport? in
                            guard let id = target["id"] as? String, let revision = target["revision"] as? Int,
                                  let report = reports.first(where:{ $0.sourceIDs.first?.uuidString == id && $0.dissolved != true }),
                                  (try? ChatCardTool.revision(report)) == revision else { return nil }
                            return report
                        }
                        guard (arguments["topics"] == nil || (name == "dissolve_topic" && arguments["id"] == nil && arguments["revision"] == nil)), !selected.isEmpty, selected.count == targets.count, Set(selected.map(\.date)).count == selected.count, selected.count <= 20 else { break }
                        let title = args["title"]?.trimmingCharacters(in: .whitespacesAndNewlines)
                        let summary = args["summary"]?.trimmingCharacters(in: .whitespacesAndNewlines)
                        if name == "rename_topic" && !(1...120).contains(title?.count ?? 0) { break }
                        if name == "update_topic_summary" && (!(1...2000).contains(summary?.utf16.count ?? 0) || selected.contains(where: { $0.summary.isEmpty })) { break }
                        for before in selected {
                            var after = before
                            if name == "rename_topic", let title { after.title = title }
                            if name == "update_topic_summary", let summary { after.summary = summary }
                            if name == "dissolve_topic" { after.dissolved = true }
                            pending.append(.topic(TopicPatch(before: before, after: after)))
                        }
                        try record(["status":"awaiting_user","changes":pending.map(\.confirmationMessage)])
                        continue
                    default: if ConversationQuery.names[name] != nil { result = try await queries.execute(name, arguments, search: search) }
                    }
                } catch is CancellationError { throw CancellationError() }
                catch { result = try AndroidMemoryTask.json(ConversationQuery.failure(error.localizedDescription)) }
                var value = (try? JSONSerialization.jsonObject(with:Data(result.utf8))) as? [String:Any] ?? ConversationQuery.failure(result)
                if let message = value["error"] as? String { value = ConversationQuery.failure(message) }
                if value["status"] as? String == "error" && ranged { currentWindow = previousRange; rangeBasis = basisBeforeCall }
                if value["status"] as? String != "error", ranged || ["read_note","read_topic","read_memory","read_memory_context","recall_conversation"].contains(name) {
                    let window = try currentWindow ?? ConversationQuery.window([:], now:history.last?.date ?? .now, current:nil, previous:nil)
                    value = ConversationQuery.annotate(value,range:ConversationQuery.wireRange(window,basis:currentWindow == nil ? "default" : rangeBasis))
                }
                try record(value)
            }
            if !pending.isEmpty {
                if pending.count == 1, case .card(let card) = pending[0] { return try finish(.confirmation(card)) }
                return try finish(.edits(EditRequest(edits: pending)))
            }
            if !called {
                let answer = answers.joined(separator: "\n")
                guard !answer.isEmpty else { throw ModelError.empty }
                return try finish(.answer(answer))
            }
            batchStart = nil
            pendingOutput = nil
        }

    }
}
