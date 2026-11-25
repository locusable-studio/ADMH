import Foundation

struct UsageEntry: Codable {
    let date: Date
    let purpose: String
    let input: Int
    let output: Int
    let cached: Int
    let reasoning: Int
    let total: Int
    let incomplete: Bool
}

enum UsageCategory: String, CaseIterable {
    case conversation = "对话", topics = "主题", memories = "记忆", summary = "全天总结", compaction = "上下文压缩", other = "其他"

    init(purpose: String) {
        switch purpose {
        case "对话", "conversation", "conversation_tool_step", "background:review_authorization": self = .conversation
        case "主题", "background:partition_topics", "background:summarize_topic": self = .topics
        case "background:extract_memories", "background:extract_conversation_memory", "background:consolidate_conversation_memory": self = .memories
        case "background:summarize_day": self = .summary
        case "compaction": self = .compaction
        default: self = .other
        }
    }
}
