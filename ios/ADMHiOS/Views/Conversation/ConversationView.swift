import SwiftUI

struct ConversationView: View {
    let clarification: Clarification?
    let choose: (String) -> Void
    let messages: [ModelMessage]
    let partial: String
    let process: [ProcessEvent]
    let replyID: UUID
    let working: Bool
    let recording: Bool
    let changing: Bool
    let toggleRecording: () -> Void
    let configured: Bool
    @Binding var draft: String
    @FocusState private var typing: Bool
    let cancelSend: () -> Void
    let send: () -> Void
    @AppStorage("chatHaptics") private var haptics = true
    @AppStorage("chatReasoning") private var showReasoning = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var visibleCount = 60
    @State private var position = ScrollPosition()
    @State private var followingLatest = true
    @State private var browsing = false

    @State private var expandedThoughts = Set<UUID>()

    private func thought(_ events: [ProcessEvent], id: UUID) -> some View {
        let expanded = expandedThoughts.contains(id)
        return VStack(alignment: .leading, spacing: 4) {
            Button {
                if expanded { expandedThoughts.remove(id) } else { expandedThoughts.insert(id) }
            } label: {
                HStack(spacing: 5) {
                    Text("思考过程")
                    Image(systemName: expanded ? "chevron.down" : "chevron.forward").font(.caption2)
                }.frame(minHeight: 44).contentShape(Rectangle())
            }
            .buttonStyle(.plain).accessibilityLabel("思考过程")
            .accessibilityValue(expanded ? "已展开" : "已收起")
            if expanded {
                VStack(alignment: .leading, spacing: 4) {
                    ForEach(Array(events.enumerated()), id: \.offset) { _, event in
                        if event.kind == .tool {
                            HStack(alignment: .firstTextBaseline, spacing: 4) {
                                Text(LocalizedStringKey(event.text)).fontWeight(.semibold)
                                if let status = event.status {
                                    Text(verbatim: "·")
                                    switch status {
                                    case "running": Text("执行中")
                                    case "conflict", "error": Text("执行失败")
                                    case "awaiting_user": Text("等待你的回应")
                                    default:
                                        if let count = event.resultCount { Text("返回 \(count) 项结果") }
                                        else { Text("已完成") }
                                    }
                                }
                            }.accessibilityElement(children: .combine)
                        } else { Text(event.text).textSelection(.enabled) }
                    }
                }.padding(.leading, 10)
                 .overlay(alignment: .leading) { Rectangle().fill(.quaternary).frame(width: 2) }
                 .padding(.bottom, 8)
            }
        }.font(.footnote).foregroundStyle(.secondary)
    }

    var body: some View {
        Group {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 12) {
                    if messages.count > visibleCount { Button("载入更早的对话") { visibleCount += 60 } }
                    ForEach(messages.suffix(visibleCount)) { message in
                        let mine = message.role == "user"
                        VStack(alignment: mine ? .trailing : .leading, spacing: 2) {
                            let events = visibleEvents(message.processEvents)
                            if !mine && !events.isEmpty {
                                thought(events, id: message.id)
                            }
                            bubble(mine: mine) {
                                HighlightedText(value: message.content)
                                    .textSelection(.enabled)
                                    .accessibilityLabel((mine ? String(localized: "我，") : "ADMH, ") + message.content)
                            }
                            if let date = message.date {
                                Text(date, format: .dateTime.month().day().hour().minute())
                                    .font(.caption2).foregroundStyle(.secondary)
                                    .padding(.horizontal, 4)
                            }
                        }.id(message.id)
                    }
                    if let clarification, !working {
                        if let questions = clarification.questions {
                            ClarificationAnswers(questions:questions, submit:choose).id(clarification.id)
                        }
                        ForEach(Array(clarification.options.enumerated()), id: \.offset) { _, option in
                            Button { choose(option) } label: {
                                ChoiceRow(title: option, symbol: "arrow.up.right", selected: false)
                            }.buttonStyle(.plain)
                        }
                    }
                    if working {
                        VStack(alignment: .leading, spacing: 2) {
                            let events = visibleEvents(process)
                            if partial.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
                                events.isEmpty {
                                HStack(spacing: 5) {
                                    Text("思考中")
                                    Image(systemName: "ellipsis")
                                        .symbolEffect(.pulse, options: .repeating, isActive: !reduceMotion)
                                        .accessibilityHidden(true)
                                }
                                .font(.footnote).foregroundStyle(.secondary)
                                .padding(.vertical, 8)
                            }
                            if !events.isEmpty { thought(events, id: replyID) }
                            if !partial.isEmpty {
                                bubble(mine: false) { HighlightedText(value: partial).textSelection(.enabled) }
                            }
                        }
                    }
                }.padding(.horizontal, 16).padding(.vertical, 12)
            }
            .overlay {
                if messages.isEmpty && clarification == nil && !working && !typing && !hasText {
                    JournalEmptyState(title: "想找哪段记忆？", symbol: "text.bubble",
                                      detail: "可以按人物、时间或事情提问。")
                        .allowsHitTesting(false)
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .safeAreaInset(edge: .bottom, alignment: .trailing, spacing: 0) {
                if !followingLatest {
                    Button("回到最新消息", systemImage: "arrow.down") {
                        followingLatest = true
                        position.scrollTo(edge: .bottom)
                    }.labelStyle(.iconOnly).buttonStyle(.glass).buttonBorderShape(.circle).controlSize(.large).padding(8)
                }
            }
            .scrollPosition($position)
            .defaultScrollAnchor(.bottom, for: .initialOffset)
            .onScrollPhaseChange { _, phase, context in
                switch phase {
                case .tracking, .interacting, .decelerating:
                    browsing = true
                case .idle:
                    guard browsing else { return }
                    browsing = false
                    let geometry = context.geometry
                    followingLatest = geometry.visibleRect.maxY >= geometry.contentSize.height - 24
                    if followingLatest { position.scrollTo(edge: .bottom) }
                default: break
                }
            }
            .onScrollGeometryChange(for: CGSize.self) { geometry in
                CGSize(width: geometry.visibleRect.height, height: geometry.contentSize.height)
            } action: { _, _ in
                if followingLatest && !browsing { position.scrollTo(edge: .bottom) }
            }
            .onChange(of: messages.last?.id) { _, _ in
                if messages.last?.role == "user" { followingLatest = true }
                if followingLatest && !browsing { position.scrollTo(edge: .bottom) }
            }
        }
        .background(.background)
        .safeAreaInset(edge: .top, spacing: 0) {
            if !typing {
                Toggle(isOn: Binding(get: { recording }, set: { if $0 != recording { toggleRecording() } })) {
                    Label {
                        Text("全天记忆").font(.subheadline.weight(.semibold))
                    } icon: {
                        Image(systemName: "waveform")
                            .foregroundStyle(recording ? Color.red : .secondary)
                            .symbolEffect(.variableColor.iterative, options: .repeating, isActive: recording && !reduceMotion)
                    }
                }
                .disabled(changing)
                .padding(.horizontal, 16).padding(.vertical, 8)
                .frame(maxWidth: .infinity)
                .background(Color(uiColor: .systemBackground))
            }
        }
        .safeAreaBar(edge: .bottom) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(alignment: .bottom, spacing: 8) {
                    TextField("输入问题，查找或整理记忆…", text: Binding(get: { draft }, set: { draft = String($0.prefix(12000)) }), axis: .vertical)
                        .focused($typing)
                        .accessibilityIdentifier("chat-input")
                        .submitLabel(.send)
                        .onSubmit { if !working && !draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { send() } }
                        .lineLimit(1...(typing ? 6 : 1)).padding(.leading, 16).padding(.vertical, 12)
                    if typing {
                        Button { typing = false } label: {
                            Label("收起输入框", systemImage: "keyboard.chevron.compact.down")
                                .labelStyle(.iconOnly)
                                .frame(width: 44, height: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("chat-collapse")
                    }
                    Button(action: working ? cancelSend : send) {
                        Label(working ? "停止生成" : "发送", systemImage: working ? "stop.fill" : "paperplane.fill")
                            .labelStyle(.iconOnly)
                            .frame(width: 44, height: 44)
                            .background(.quaternary.opacity(0.55), in: Circle())
                    }
                    .buttonStyle(.borderless)
                    .tint(.primary)
                    .disabled(!working && !hasText)
                    .accessibilityIdentifier("chat-composer-action")
                }
                .padding(4)
                .glassEffect(in: .rect(cornerRadius: 26))
            }.padding(.horizontal).padding(.vertical, 6)
        }
        .sensoryFeedback(.selection, trigger: messages.last?.id) { _, _ in haptics }
    }

    private func bubble<Content: View>(mine: Bool, @ViewBuilder content: () -> Content) -> some View {
        content()
            .messageBubble(outgoing: mine)
            .padding(mine ? .leading : .trailing, 40)
            .frame(maxWidth: .infinity, alignment: mine ? .trailing : .leading)
    }

    private func visibleEvents(_ events: [ProcessEvent]) -> [ProcessEvent] {
        events.filter { $0.kind == .tool || (showReasoning && !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) }
    }

    private var hasText: Bool { !draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
}

private struct ClarificationAnswers: View {
    let questions: [Clarification.Question]
    let submit: (String) -> Void
    @State private var choices: [Int:Set<String>] = [:]
    @State private var text: [Int:String] = [:]

    private func answer(_ index: Int) -> String {
        let selected = choices[index] ?? []
        let values = (questions[index].options ?? []).filter(selected.contains)
        return (values + [text[index,default:""].trimmingCharacters(in:.whitespacesAndNewlines)]).filter { !$0.isEmpty }.joined(separator:"、")
    }

    var body: some View {
        VStack(alignment:.leading,spacing:12) {
            ForEach(questions.indices,id:\.self) { index in
                let question = questions[index]
                VStack(alignment: .leading, spacing: 6) {
                    if index > 0 { Divider().padding(.vertical, 4) }
                    if question.options?.isEmpty == false {
                        Text(question.multiple == true ? "可多选" : "单选").font(.caption).foregroundStyle(.secondary)
                    }
                    Text(question.question).font(.subheadline.weight(.semibold))
                    if let detail = question.detail { Text(detail).font(.footnote).foregroundStyle(.secondary) }
                    ForEach(question.options ?? [],id:\.self) { option in
                        Button {
                            if question.multiple == true {
                                if choices[index,default:[]].contains(option) { choices[index]?.remove(option) }
                                else { choices[index,default:[]].insert(option) }
                            } else { choices[index] = [option] }
                        } label: {
                            let selected = choices[index,default:[]].contains(option)
                            ChoiceRow(title: option, symbol: question.multiple == true
                                      ? (selected ? "checkmark.square.fill" : "square")
                                      : (selected ? "checkmark.circle.fill" : "circle"), selected: selected)
                        }.buttonStyle(.plain)
                        .accessibilityAddTraits(choices[index,default:[]].contains(option) ? .isSelected : [])
                    }
                    TextField("填写回答",text:Binding(get:{text[index,default:""]},set:{text[index]=$0})).textFieldStyle(.plain)
                        .padding(.horizontal, 12).padding(.vertical, 10)
                        .background(Color(uiColor: .secondarySystemFill), in: .rect(cornerRadius: 10))
                }
            }
            Button("提交回答") { submit(questions.indices.map { questions[$0].question + "：" + answer($0) }.joined(separator:"\n")) }
                .buttonStyle(.bordered).disabled(questions.indices.contains { answer($0).isEmpty })
                .frame(maxWidth: .infinity, alignment: .trailing)
        }
        .padding(12)
        .background(Color(uiColor: .secondarySystemGroupedBackground), in: .rect(cornerRadius: 14))
        .overlay { RoundedRectangle(cornerRadius: 14).strokeBorder(.quaternary).allowsHitTesting(false) }
    }
}

private struct ChoiceRow: View {
    let title: String
    let symbol: String
    let selected: Bool

    var body: some View {
        HStack(spacing: 10) {
            Text(title).font(.subheadline).multilineTextAlignment(.leading)
            Spacer(minLength: 8)
            Image(systemName: symbol).foregroundStyle(selected ? Color.accentColor : .secondary).accessibilityHidden(true)
        }
        .padding(.horizontal, 12).padding(.vertical, 6).frame(minHeight: 44)
        .background(selected ? Color.accentColor.opacity(0.1) : Color(uiColor: .secondarySystemFill), in: .rect(cornerRadius: 10))
        .contentShape(Rectangle())
    }
}
