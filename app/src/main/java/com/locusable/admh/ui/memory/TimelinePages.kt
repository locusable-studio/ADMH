package com.locusable.admh.ui.memory

import com.locusable.admh.capture.*

internal data class TimelinePage<T>(val rows: List<T>, val hasMore: Boolean)

internal suspend fun <T> loadTimelinePages(
    requestedPages: Int,
    pageSize: Int,
    keepThrough: T?,
    reached: (T, T) -> Boolean,
    initialRows: List<T> = emptyList(),
    fetch: suspend (offset: Int, cursor: T?) -> List<T>,
): TimelinePage<T> {
    require(requestedPages > 0 && pageSize > 0)
    val rows = initialRows.toMutableList()
    var cursor: T? = rows.lastOrNull()
    var page = (rows.size + pageSize - 1) / pageSize
    while (true) {
        val next = fetch(rows.size, cursor)
        rows.addAll(next)
        page++
        val more = next.size == pageSize
        val boundaryReached = keepThrough == null || next.lastOrNull()?.let { reached(it, keepThrough) } == true
        if (!more || (page >= requestedPages && boundaryReached)) return TimelinePage(rows, more)
        val tail = next.last()
        check(tail != cursor) { "Pagination did not advance" }
        cursor = tail
    }
}
