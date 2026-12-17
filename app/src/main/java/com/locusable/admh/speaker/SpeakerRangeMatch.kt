package com.locusable.admh.speaker

internal fun matchForRange(start: Int, end: Int, spans: List<SpeakerSpan>): SpeakerMatch {
    val overlaps = spans.mapNotNull { span ->
        val length = minOf(end,span.end)-maxOf(start,span.start)
        if (length>0) span.match to length else null
    }
    if (overlaps.isEmpty()) return SpeakerMatch(status="unidentified")
    if (overlaps.all { it.first.status=="disabled" }) return SpeakerMatch()
    val self = overlaps.filter { (match, _) ->
        match.status == "matched" && match.isSelf && match.id == SpeakerStore.SELF_ID && match.score > SpeakerMath.MATCH
    }
    val selfSamples = self.sumOf { it.second }
    val duration = end - start
    val selfCoverage = selfSamples.toFloat() / duration
    val others = overlaps.filter { it.first.status == "other" }
    val simultaneous = overlaps.filter { it.first.status == "overlap" }.sumOf { it.second }
    if (simultaneous >= duration * 0.8)
        return SpeakerMatch(status = "overlap", selfCoverage = selfCoverage)
    if (selfSamples > 0 && (others.isNotEmpty() || simultaneous > 0))
        return SpeakerMatch(status = "unidentified", selfCoverage = selfCoverage)
    if (selfSamples * 100L > duration * 35L)
        return self.minBy { it.first.score }.first.copy(selfCoverage = selfCoverage)
    if (others.sumOf { it.second } >= duration*0.8)
        return SpeakerMatch(status="other", score=others.minOf { it.first.score }, selfCoverage = selfCoverage)
    return SpeakerMatch(status = "unidentified", score = overlaps.maxOf { (match, _) -> match.score }, selfCoverage = selfCoverage)
}
