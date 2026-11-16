package com.locusable.admh.domain.text

private val punctuationOnly = Regex("[\\p{P}\\p{Z}\\s]*")

internal fun hasTranscriptContent(text: String): Boolean = !punctuationOnly.matches(text)
