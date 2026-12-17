package com.locusable.admh.domain.text

import java.util.Locale

private val punctuationOnly = Regex("[\\p{P}\\p{Z}\\s]*")
private val noiseSeparators = Regex("[\\p{P}\\p{S}\\p{Z}\\s]+")
private val lowInformationWords = setOf(
    "yeah", "yeh", "yea", "yep", "yes", "yup", "ok", "okay", "oh", "oops", "the", "a", "an",
    "look", "right", "allright", "well", "no", "wow", "hmm", "huh", "uh", "um", "ah", "eh",
    "ha", "haha", "hi", "hello", "bye", "thanks", "thankyou", "sorry", "sure", "fine", "good",
    "great", "really", "siri", "i",
    "好的", "好吧", "行吧", "行", "对", "是", "可以", "没事", "谢谢", "然后", "就是", "这个",
    "那个", "这样", "嗯嗯", "哦哦", "对对", "好好", "是是", "行行行",
)
private val chineseInterjections = "嗯啊哦呃额诶欸哎唉呀嘛哈呵喂喔噢唔哇"
private const val KANA_START = '\u3040'
private const val KANA_END = '\u30ff'

internal fun hasTranscriptContent(text: String): Boolean = !punctuationOnly.matches(text)

/**
 * Short isolated fillers and likely ASR hallucinations (for example "Yeah", "嗯。" or short kana) are
 * kept as raw records for audit, but are hidden by default and excluded from model input.
 * Rules stay conservative so a short fragment with real information ("就20分") is not discarded.
 */
internal fun isLowInformationTranscript(text: String): Boolean {
    val normalized = noiseSeparators.replace(text, "").lowercase(Locale.ROOT)
    if (normalized.isEmpty()) return true
    if (normalized in lowInformationWords) return true
    if (normalized.length == 1) return true
    if (normalized.length <= 4 && normalized.all { it in chineseInterjections }) return true
    if (normalized.length <= 6 && normalized.all { it == 'ー' || it in KANA_START..KANA_END }) return true
    return false
}
