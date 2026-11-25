import Foundation

struct TranscriptPart: Codable {
    let start: Float
    let end: Float
    let text: String
    var tokens: [String]?
    var offsets: [Float]?
}

struct Memory: Codable, Identifiable {
    var sessionID: UUID?
    var parts: [TranscriptPart]?
    var speakers: [SpeakerInterval]?
    var id: UUID
    var date: Date
    var transcript: String

}
