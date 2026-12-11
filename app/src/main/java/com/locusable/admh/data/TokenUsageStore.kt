package com.locusable.admh.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.domain.usage.TokenUsageBucket
import com.locusable.admh.domain.usage.TokenUsageCategory
import com.locusable.admh.domain.usage.TokenUsagePeriod
import com.locusable.admh.domain.usage.TokenUsageRange
import com.locusable.admh.domain.usage.TokenUsageReport
import com.locusable.admh.domain.usage.TokenUsageTotals
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal fun SQLiteDatabase.createTokenUsageTables() {
    execSQL("""CREATE TABLE token_usage (
        at INTEGER NOT NULL, category TEXT NOT NULL, input_tokens INTEGER, output_tokens INTEGER,
        cached_tokens INTEGER, total_tokens INTEGER
    )""".trimIndent())
    execSQL("CREATE INDEX token_usage_time ON token_usage(at)")
    execSQL("CREATE TABLE token_usage_import (source TEXT PRIMARY KEY NOT NULL)")
}

internal object TokenUsageStore {
    val changes = MutableStateFlow(0L)

    fun record(context: Context, entry: JSONObject, diagnostics: File?) {
        val db = RecordingDatabase.get(context).writableDatabase
        importExisting(context, db, diagnostics)
        insert(db, entry)
        changes.update { it + 1 }
    }

    suspend fun report(
        context: Context,
        period: TokenUsagePeriod,
        range: TokenUsageRange?,
        today: LocalDate,
        zone: ZoneId,
    ): TokenUsageReport = withContext(Dispatchers.IO) {
        val db = RecordingDatabase.get(context).writableDatabase
        val diagnostics = runCatching {
            if (AppStorage.available()) AppStorage.directory(context, "diagnostics") else null
        }.getOrNull()
        importExisting(context, db, diagnostics)
        db.readTokenUsage(period, range, today, zone)
    }

    private fun importExisting(context: Context, db: SQLiteDatabase, diagnostics: File?) {
        importDirectory(db, "private", context.noBackupFilesDir)
        if (diagnostics != null) importDirectory(db, "diagnostics", diagnostics)
    }

    private fun importDirectory(db: SQLiteDatabase, source: String, directory: File) {
        if (hasImport(db, source)) return
        db.inTransaction {
            if (hasImport(this, source)) return@inTransaction
            for (name in listOf("response-usage.previous.jsonl", "response-usage.jsonl")) {
                val file = File(directory, name)
                if (file.isFile) file.useLines { lines ->
                    lines.forEach { line ->
                        runCatching { JSONObject(line) }.getOrNull()?.let { insert(this, it) }
                    }
                }
            }
            execSQL("INSERT INTO token_usage_import(source) VALUES(?)", arrayOf(source))
        }
    }

    private fun hasImport(db: SQLiteDatabase, source: String): Boolean =
        db.rawQuery("SELECT 1 FROM token_usage_import WHERE source=?", arrayOf(source)).use { it.moveToFirst() }

    private fun insert(db: SQLiteDatabase, entry: JSONObject) {
        val at = entry.optLong("at", -1)
        if (at < 0) return
        db.insertOrThrow("token_usage", null, ContentValues().apply {
            put("at", at)
            put("category", TokenUsageCategory.fromPurpose(entry.optString("purpose")).name)
            for ((column, field) in listOf(
                "input_tokens" to "inputTokens", "output_tokens" to "outputTokens",
                "cached_tokens" to "cachedInputTokens", "total_tokens" to "totalTokens",
            )) {
                val value = entry.opt(field) as? Number
                if (value != null && value.toLong() >= 0) put(column, value.toLong()) else putNull(column)
            }
        })
    }
}

internal fun SQLiteDatabase.readTokenUsage(
    period: TokenUsagePeriod,
    range: TokenUsageRange?,
    today: LocalDate,
    zone: ZoneId,
): TokenUsageReport {
    fun LocalDate.bound() = atStartOfDay(zone).toInstant().toEpochMilli().toString()

    val buckets = period.buckets(range)
    val bucketSql = if (buckets.isEmpty()) "0" else buckets.indices.joinToString(" ", "CASE ", " END") {
        "WHEN at < ? THEN $it"
    }
    val cutoff = today.plusDays(1)
    val end = if (range == null) cutoff else minOf(range.endExclusive, cutoff)
    val where = if (range == null) "at < ?" else "at >= ? AND at < ?"
    val args = buildList {
        buckets.forEach { add(it.endExclusive.bound()) }
        range?.let { add(it.start.bound()) }
        add(end.bound())
    }.toTypedArray()
    val categories = mutableMapOf<TokenUsageCategory, TokenUsageTotals>()
    val usageByBucket = MutableList(buckets.size) { TokenUsageTotals() }
    rawQuery("""
        SELECT $bucketSql AS bucket, category, SUM(input_tokens), SUM(output_tokens), SUM(cached_tokens),
            SUM(COALESCE(total_tokens, input_tokens + output_tokens, input_tokens, output_tokens)),
            COUNT(*), SUM(CASE WHEN input_tokens IS NULL OR output_tokens IS NULL THEN 1 ELSE 0 END)
        FROM token_usage WHERE $where GROUP BY bucket, category
    """.trimIndent(), args).use { cursor ->
        fun reported(column: Int) = if (cursor.isNull(column)) null else cursor.getLong(column)
        while (cursor.moveToNext()) {
            val category = TokenUsageCategory.valueOf(cursor.getString(1))
            val usage = TokenUsageTotals(reported(2), reported(3), reported(4), reported(5),
                cursor.getLong(6), cursor.getLong(7))
            categories[category] = (categories[category] ?: TokenUsageTotals()) + usage
            if (buckets.isNotEmpty()) {
                val index = cursor.getInt(0)
                usageByBucket[index] += usage
            }
        }
    }
    return TokenUsageReport(categories, buckets.mapIndexed { index, bucket -> TokenUsageBucket(bucket, usageByBucket[index]) })
}
