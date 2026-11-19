package com.locusable.admh.speech

import com.locusable.admh.domain.memory.MemoryTextSegments
import com.locusable.admh.domain.memory.AudioTags
import com.locusable.admh.domain.text.hasTranscriptContent

internal data class TimedText(val text: String, val start: Int, val end: Int)
internal data class TimedTranscript(val text: String, val parts: List<TimedText>, val aligned: Boolean,
    val words: List<TimedText> = parts, val audioTags: AudioTags? = null)

internal fun timedSentences(words: List<TimedText>): List<TimedText> {
    if (words.isEmpty()) return emptyList()
    val text=words.joinToString("") { it.text }
    val positions=mutableListOf<Int>()
    words.forEachIndexed { index, word -> word.text.filterNot(Char::isWhitespace).forEach { positions.add(index) } }
    var offset=0
    return MemoryTextSegments.split(text).map { sentence ->
        val length=sentence.count { !it.isWhitespace() }
        val first=positions[offset]
        val last=positions[offset+length-1]
        offset+=length
        TimedText(sentence,words[first].start,words[last].end)
    }.filter { hasTranscriptContent(it.text) }
}

internal fun timedTranscript(text: String, tokens: Array<String>, timestamps: FloatArray, sampleCount: Int): TimedTranscript {
    if (text.isBlank()) return TimedTranscript(text, emptyList(), true)
    fun fallback() = TimedTranscript(text, listOf(TimedText(text, 0, sampleCount)), false)
    if (tokens.isEmpty() || tokens.size != timestamps.size || timestamps.any { !it.isFinite() || it < 0 } ||
        timestamps.asList().zipWithNext().any { (a,b) -> b < a }) return fallback()
    val decoded=tokens.map { it.replace('▁',' ') }
    if (decoded.joinToString("").filterNot(Char::isWhitespace) != text.filterNot(Char::isWhitespace)) return fallback()
    val positions=mutableListOf<Int>()
    decoded.forEachIndexed { index, token -> token.filterNot(Char::isWhitespace).forEach { positions.add(index) } }
    val words=mutableListOf<TimedText>()
    var nonSpace=0
    var begin=0
    fun asciiWord(char: Char) = char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char=='\''
    var firstToken=positions.firstOrNull() ?: return fallback()
    var lastToken=firstToken
    for (index in text.indices) {
        val char=text[index]
        if (char.isWhitespace()) continue
        val token=positions[nonSpace++]
        val continues= index>0 && asciiWord(char) && asciiWord(text[index-1])
        if (token!=lastToken && !continues) {
            val start=(timestamps[firstToken]*16000).toInt().coerceIn(0,sampleCount)
            val end=(timestamps[token]*16000).toInt().coerceIn(start,sampleCount)
            words.add(TimedText(text.substring(begin,index),start,end))
            begin=index
            firstToken=token
        }
        lastToken=token
    }
    val start=(timestamps[firstToken]*16000).toInt().coerceIn(0,sampleCount)
    val end=((timestamps[lastToken]+.12f)*16000).toInt().coerceIn(start,sampleCount)
    words.add(TimedText(text.substring(begin),start,end))
    return TimedTranscript(text,timedSentences(words),true,words)
}

internal data class TranscriptWindow(val committed: List<TimedText>, val retainedFrom: Int?)
internal fun transcriptWindow(transcript: TimedTranscript, sampleCount: Int, continuation: Boolean, skipBefore: Int): TranscriptWindow {
    val words=transcript.words.filter { it.end > skipBefore }
    if (!continuation || !transcript.aligned || words.isEmpty()) return TranscriptWindow(words,null)
    val threshold=(sampleCount-32000).coerceAtLeast(0)
    val index=words.indexOfFirst { it.end>=threshold }.let { if(it<0) words.size else it }
    val retained=words.getOrNull(index)?.start ?: threshold
    if (sampleCount-retained>160000) return TranscriptWindow(words,null)
    return TranscriptWindow(words.take(index), retained)
}
