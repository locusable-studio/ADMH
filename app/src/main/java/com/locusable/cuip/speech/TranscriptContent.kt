package com.locusable.cuip.speech

private val punctuationOnly = Regex("[\\p{P}\\p{Z}\\s]*")

internal fun hasTranscriptContent(text: String): Boolean = !punctuationOnly.matches(text)
