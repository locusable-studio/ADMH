package com.locusable.admh.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.domain.usage.TokenUsageCategory
import com.locusable.admh.domain.usage.TokenUsageRange
import com.locusable.admh.domain.usage.TokenUsageTotals
import java.io.File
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

    suspend fun totals(context: Context, range: TokenUsageRange?, zone: ZoneId): Map<TokenUsageCategory, TokenUsageTotals> =
        withContext(Dispatchers.IO) {
            val db = RecordingDatabase.get(context).writableDatabase
            val diagnostics = runCatching {
                if (AppStorage.available()) AppStorage.directory(context, "diagnostics") else null
            }.getOrNull()
            importExisting(context, db, diagnostics)
            val where = if (range == null) "" else "WHERE at>=? AND at<?"
            db.rawQuery("""
                SELECT category, SUM(input_tokens), SUM(output_tokens), SUM(cached_tokens),
                SUM(COALESCE(total_tokens, COALESCE(input_tokens,0)+COALESCE(output_tokens,0))),
                COUNT(*), SUM(CASE WHEN input_tokens IS NULL OR output_tokens IS NULL THEN 1 ELSE 0 END)
                FROM token_usage $where GROUP BY category
            """.trimIndent(), range?.bounds(zone)).use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) put(TokenUsageCategory.valueOf(cursor.getString(0)),
                        TokenUsageTotals(cursor.getLong(1), cursor.getLong(2), cursor.getLong(3),
                            cursor.getLong(4), cursor.getLong(5), cursor.getLong(6)))
                }
            }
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
