import OSLog
import SwiftUI

struct Home: View {
    @AppStorage("appearance") private var appearance = "system"
    @State private var capture = Capture.shared
    @State private var settings = ModelSettings.saved
    @State private var search = MemorySearch()
    @AppStorage("conversationComposerDraft") private var draft = ""
    @AppStorage("chatReasoning") private var showReasoning = false
    @State private var partial = ""
    @State private var process: [ProcessEvent] = []
    @State private var replyID = UUID()
    @State private var working = false
    @State private var responseTask: Task<Void, Never>?
    @State private var historyReadError: Error?
    @State private var savedMessageCount = 0
    @State private var messages: [ModelMessage] = []
    private var batches: [RecallBatch] { (reports.map(\.recallBatch) + organization.ledger.direct).sorted { $0.date > $1.date } }
    @State private var request: EditRequest?
    @State private var organization = OrganizationQueue.shared
    private var reports: [MemoryReport] { organization.reports }
    private var reviews: [DailyReview] { organization.reviews }
    @AppStorage("assistantPreference") private var preference = ""
    @State private var clarification: Clarification?
    @State private var revision = 0
    @State private var loadedArchive = false

    var body: some View {
        Workspace { open in
            ConversationView(clarification: clarification, choose: { answer in
                draft = answer
                if responseTask == nil { responseTask = Task { await send(); responseTask = nil } }
            }, messages: messages, partial: partial, process: process, replyID:replyID, working: working, recording: capture.recording, changing: capture.changing, toggleRecording: toggleCapture, configured: (try? ModelSettings.saved.endpoint()) != nil, draft: $draft, cancelSend: { responseTask?.cancel() }) {
                if (try? ModelSettings.saved.endpoint()) == nil { open(.model) } else if responseTask == nil { responseTask = Task { await send(); responseTask = nil } }
            }
        } detail: { page in
            switch page {
            case .preference:
                PreferenceEditor(preference: $preference)
            case .model:
                ModelConfiguration(settings: $settings) { revision += 1; Recovery.scheduleOrganization() }
            case .settings:
                SettingsView(settings: $settings, preference: $preference, reasoning: $showReasoning) { revision += 1; Recovery.scheduleOrganization() }
            case .memory:
                MemoryTimeline(reviews: reviews, reports: reports.filter { $0.dissolved != true }, capture: capture) { capture.processPending(); revision += 1 }
            case .recall:
                RecallLibrary(reports: batches, summaryDays: Set(reviews.map { Calendar.current.startOfDay(for: $0.date) }))
            }
        }
        .preferredColorScheme(appearance == "system" ? nil : appearance == "dark" ? .dark : .light)
        .task(id: loadedArchive ? (try? JSONEncoder().encode(batches.flatMap(\.cards))) : nil) {
            guard loadedArchive else { return }
            do { try await Reminders.reconcile(batches.flatMap(\.cards)) }
            catch { if !Task.isCancelled { Logger().error("Reminder reconciliation failed: \(error.localizedDescription)") } }
        }
        .background {
            if let plan = request {
                EditConfirmationPrompt(plan: plan) {
                    try organization.commit(plan)
                    let resume = try ConversationSession.resolve(plan, in: JournalDatabase.shared.get(), accepted: true)
                    try dismissRequest()
                    if resume {
                        markApprovedSteps()
                        responseTask = Task { await send(resuming: true); responseTask = nil }
                    }
                } cancel: { try cancelProposal(plan) }
                .id(plan.id)
            }
        }
        .task(id: request?.id) {
            guard let plan = request, let expiry = plan.expiresAt else { return }
            do {
                try await Task.sleep(for: .seconds(max(0, expiry.timeIntervalSinceNow)))
                try Task.checkCancellation()
                if request?.id == plan.id { try expireProposal(plan, resume: true) }
            } catch is CancellationError {} catch { capture.error = error.localizedDescription }
        }
        .onAppear {
            do {
                let database = try JournalDatabase.shared.get()
                messages = try database.history()
                savedMessageCount = messages.count
                if let data = try database.data("pendingConfirmation") {
                    let saved = try JSONDecoder().decode(EditRequest.self, from: data)
                    if organization.ledger.receipts.contains(saved.id) {
                        try ConversationSession.resolve(saved,in:database,accepted:true)
                        try dismissRequest()
                    } else if saved.expiresAt.map({ $0 <= .now }) == true { try expireProposal(saved, resume: false) }
                    else { request = saved }
                }
                clarification = try database.data("clarification").map { try JSONDecoder().decode(Clarification.self, from: $0) }
            } catch { historyReadError = error; capture.error = error.localizedDescription }
            if !loadedArchive, request == nil, messages.last?.role == "user", responseTask == nil,
               let data = try? JournalDatabase.shared.get().data("activeTurn"),
               let snapshot = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               snapshot["turn"] as? String == messages.last?.id.uuidString {
                responseTask = Task { await send(resuming: true); responseTask = nil }
            }
            loadedArchive = true
            capture.processPending()
            Task { if !(await VoiceRecovery.recover()) { Recovery.scheduleVoiceRecovery() } }
        }
        .task(id: revision) {
            while !Task.isCancelled {
                await generate()
                do { try await Task.sleep(for: .seconds(max(60, Recovery.nextOrganizationDate().timeIntervalSinceNow))) }
                catch { return }
            }
        }
        .alert("ADMH", isPresented: Binding(get: { capture.error != nil }, set: { if !$0 { capture.error = nil } })) {
            Button("好") { capture.error = nil }
        } message: { Text(capture.error ?? "") }
    }

    private func saveHistory() throws {
        if let historyReadError { throw historyReadError }
        try JournalDatabase.shared.get().appendMessages(messages.dropFirst(savedMessageCount))
        savedMessageCount = messages.count
    }


    private func toggleCapture() {
        Task {
            do { try await capture.setRecording(!capture.recording) }
            catch { capture.error = error.localizedDescription }
        }
    }

    private func stage(_ plan: EditRequest) throws {
        try JournalDatabase.shared.get().set(JSONEncoder().encode(plan), for: "pendingConfirmation")
        request = plan
    }

    private func dismissRequest() throws {
        try JournalDatabase.shared.get().set(nil, for: "pendingConfirmation")
        request = nil
    }

    private func markApprovedSteps() {
        for i in process.indices where process[i].status == "awaiting_user" { process[i].status = "committed" }
    }

    private func cancelProposal(_ plan: EditRequest) throws {
        let database = try JournalDatabase.shared.get()
        if try ConversationSession.resolve(plan,in:database,accepted:false), let turn = messages.last?.id {
            try ConversationSession.archiveCompletedRounds(in:database,turn:turn)
            try database.set(nil,for:"activeTurn")
        }
        try dismissRequest()
        messages.append(ModelMessage(role:"assistant", content:String(localized:"已取消尚未执行的提案，之前完成的修改保留。")))
        try saveHistory()
    }

    private func expireProposal(_ plan: EditRequest, resume: Bool) throws {
        let resolved = try ConversationSession.resolve(plan, in: JournalDatabase.shared.get(), accepted: false, expired: true)
        try dismissRequest()
        if resolved && resume && responseTask == nil {
            responseTask = Task { await send(resuming: true); responseTask = nil }
        }
    }

    private func handle(_ proposed: EditRequest) throws -> Bool {
        var plan = proposed
        plan.turnID = messages.last?.id
        if !plan.requiresConfirmation || organization.ledger.receipts.contains(plan.id) || UserDefaults.standard.bool(forKey:"fullAccess") {
            try organization.commit(plan)
            markApprovedSteps()
            return try ConversationSession.resolve(plan,in:JournalDatabase.shared.get(),accepted:true)
        }
        try stage(plan)
        return false
    }

    private func send(resuming: Bool = false) async {
        guard !working else { return }
        replyID = UUID()
        partial = ""
        if !resuming { process = [] }
        clarification = nil
        do { try JournalDatabase.shared.get().set(nil, for: "clarification") } catch { capture.error = error.localizedDescription; return }
        working = true
        defer { working = false }
        if !resuming {
            messages.append(ModelMessage(role: "user", content: draft))
            draft = ""
        }
        var awaitingAgent = false
        do {
            try saveHistory()
            while true {
                let agent = ConversationAgent(config: .saved, search: search, memories: try await capture.history(), reports: reports.filter { $0.dissolved != true }, batches: batches, history: messages, preference: preference, records: organization.ledger.records, database: try JournalDatabase.shared.get())
                awaitingAgent = true
                let result = try await agent.run(onToolResult: { name, status, count in
                    guard let index = process.firstIndex(where: { $0.tool == name && $0.status == "running" }) else { return }
                    process[index].status = status
                    process[index].resultCount = count
                }) { type, value in
                    switch type {
                    case "response.output_text.delta": partial += value
                    case "response.reasoning_summary_text.delta":
                        if process.last?.kind == .reasoning { process[process.count - 1].text += value }
                        else { process.append(ProcessEvent(kind: .reasoning, text: value)) }
                    case "tool":
                        let labels = ["search_memory":"查找原文","read_memory":"读取原文","search_topics":"查找主题","read_topic":"读取主题","search_notes":"查找回忆卡片","read_note":"读取回忆卡片","memory_overview":"读取记忆概览","recall_conversation":"查找历史对话","read_long_term_memory":"读取用户偏好","search_vocabulary":"查找词汇","change_vocabulary":"更新词汇","apply_changes":"变更回忆卡片","set_reminder":"设置提醒","undo_changes":"撤销变更","list_changes":"读取变更记录","remember_preference":"保存偏好","ask_user":"请求澄清","skill":"加载技能","rename_topic":"变更主题","update_topic_summary":"变更主题","dissolve_topic":"变更主题","read_memory_context":"读取原文"]
                        process.append(ProcessEvent(kind: .tool, text: labels[value] ?? "调用工具", tool: value, status: "running"))
                        partial = ""
                    default: break
                    }
                }
                awaitingAgent = false
                try Task.checkCancellation()
                if let turn = messages.last?.id { try ConversationSession.archiveCompletedRounds(in: JournalDatabase.shared.get(), turn: turn) }
                switch result {
                case let .answer(answer): messages.append(ModelMessage(id:replyID, process: process.isEmpty ? nil : process, role: "assistant", content: answer))
                case let .confirmation(change):
                    if try handle(EditRequest(id: change.id, edits: [.card(change)])) { continue }
                    return
                case let .edits(plan):
                    if try handle(plan) { continue }
                    return
                case let .clarify(question):
                    clarification = question
                    messages.append(ModelMessage(id: replyID, process: process, role: "assistant", content: question.question))
                    try JournalDatabase.shared.get().set(JSONEncoder().encode(question), for: "clarification")
                }
                try saveHistory()
                try JournalDatabase.shared.get().set(nil, for: "activeTurn")
                break
            }
        } catch {
            if Task.isCancelled {
                messages.append(ModelMessage(role:"assistant", content:String(localized:"任务已停止；已完成的笔记修改保留，可通过撤销恢复。")))
                do {
                    try saveHistory()
                    try JournalDatabase.shared.get().set(nil, for:"activeTurn")
                } catch { capture.error = error.localizedDescription }
            }
            else if awaitingAgent {
                messages.append(ModelMessage(role:"assistant", content:String(localized:"\(error.localizedDescription)。解决后请重新发送问题。")))
                do {
                    try saveHistory()
                    try JournalDatabase.shared.get().set(nil, for:"activeTurn")
                } catch { capture.error = error.localizedDescription }
            } else { capture.error = error.localizedDescription }
        }
    }

    private func generate() async {
        do { try await organization.process() }
        catch is CancellationError { return }
        catch { Logger().error("Scheduled organization failed: \(error.localizedDescription)") }
    }
}
