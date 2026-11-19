package com.locusable.admh.speaker

internal fun matchForRange(start: Int, end: Int, spans: List<SpeakerSpan>): SpeakerMatch {
    val overlaps = spans.mapNotNull { span ->
        val length = minOf(end,span.end)-maxOf(start,span.start)
        if (length>0) span.match to length else null
    }
    if (overlaps.isEmpty()) return SpeakerMatch(status="unidentified")
    if (overlaps.all { it.first.status=="disabled" }) return SpeakerMatch()
    val identified = overlaps.filter { (match, _) -> match.status == "matched" && match.id != null }
        .groupBy { (match, _) -> match.id.takeUnless { match.isSelf } }
    val best=identified.maxByOrNull { (_,parts) -> parts.sumOf { it.second } }
    if (best!=null && best.value.sumOf { it.second } >= (end-start)*0.8) return best.value.minBy { it.first.score }.first
    val others = overlaps.filter { it.first.status == "other" }
    if (others.sumOf { it.second } >= (end-start)*0.8) return SpeakerMatch(status="other", score=others.minOf { it.first.score })
    if (overlaps.filter { it.first.status == "overlap" }.sumOf { it.second } >= (end-start)*0.8)
        return SpeakerMatch(status = "overlap")
    return SpeakerMatch(status = "unidentified", score = overlaps.maxOf { (match, _) -> match.score })
}
