package com.locusable.admh.speaker

internal fun speakerRecognitionOffset(enabledSince: Long, startedAt: Long, sampleCount: Int): Int {
    require(sampleCount >= 0)
    if (enabledSince < 0) return sampleCount
    if (enabledSince <= startedAt) return 0
    return ((enabledSince - startedAt).coerceAtMost(sampleCount.toLong()) * 16L)
        .coerceAtMost(sampleCount.toLong()).toInt()
}

internal suspend fun identifyEnabledAudio(
    samples: FloatArray, startedAt: Long, setting: () -> Long,
    identify: suspend (FloatArray) -> List<SpeakerSpan>,
): List<SpeakerSpan> {
    val enabledSince = setting()
    val offset = speakerRecognitionOffset(enabledSince, startedAt, samples.size)
    val disabled = SpeakerSpan(0, samples.size, SpeakerMatch())
    if (offset == samples.size) return listOf(disabled)
    val matches = identify(if (offset == 0) samples else samples.copyOfRange(offset, samples.size))
    if (setting() != enabledSince) return listOf(disabled)
    return buildList {
        if (offset > 0) add(SpeakerSpan(0, offset, SpeakerMatch()))
        addAll(matches.map { it.copy(start = it.start + offset, end = it.end + offset) })
    }
}
