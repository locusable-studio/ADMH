package com.locusable.admh.data.settings

import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import com.locusable.admh.data.AppStorage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal object StoragePreferences {
    private val files = ConcurrentHashMap<String, SharedPreferences>()
    private val allowed = setOf("language", "conversation_visibility", "ambient-capture", "appearance",
        "harness_sessions", "onboarding", "assistant-options", "custom-vocabulary", "memory-display", "speaker-recognition", "model-updates",
        "chat-long-term-memory")
    fun get(context: Context, name: String): SharedPreferences {
        require(name in allowed)
        val path = File(AppStorage.directory(context, "settings"), "$name.json")
        return files.computeIfAbsent(path.absolutePath) { JsonPreferences(path) }
    }
}

private class JsonPreferences(path: File) : SharedPreferences {
    private val file = AtomicFile(path)
    private var data = if (path.exists()) JSONObject(String(file.readFully(), Charsets.UTF_8)) else JSONObject()
    private val listeners = java.util.Collections.newSetFromMap(java.util.WeakHashMap<SharedPreferences.OnSharedPreferenceChangeListener, Boolean>())
    @Synchronized override fun getAll(): MutableMap<String, *> = data.keys().asSequence().associateWith { data.get(it) }.toMutableMap()
    @Synchronized override fun contains(key: String?) = data.has(key)
    @Synchronized override fun getString(key: String?, defValue: String?) = if (data.has(key)) data.getString(key) else defValue
    @Synchronized override fun getBoolean(key: String?, defValue: Boolean) = data.optBoolean(key, defValue)
    @Synchronized override fun getInt(key: String?, defValue: Int) = data.optInt(key, defValue)
    @Synchronized override fun getLong(key: String?, defValue: Long) = data.optLong(key, defValue)
    @Synchronized override fun getFloat(key: String?, defValue: Float) = data.optDouble(key, defValue.toDouble()).toFloat()
    @Synchronized override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        data.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) }.toMutableSet() } ?: defValues
    @Synchronized override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) { listeners.add(listener) }
    @Synchronized override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) { listeners.remove(listener) }
    override fun edit(): SharedPreferences.Editor = Editor()
    private inner class Editor : SharedPreferences.Editor {
        private val updates = linkedMapOf<String, Any?>()
        private var clear = false
        private fun put(key: String?, value: Any?) = apply { updates[requireNotNull(key)] = value }
        override fun putString(key: String?, value: String?) = put(key, value)
        override fun putStringSet(key: String?, values: MutableSet<String>?) = put(key, values?.let { JSONArray(it.toList()) })
        override fun putInt(key: String?, value: Int) = put(key, value)
        override fun putLong(key: String?, value: Long) = put(key, value)
        override fun putFloat(key: String?, value: Float) = put(key, value)
        override fun putBoolean(key: String?, value: Boolean) = put(key, value)
        override fun remove(key: String?) = put(key, null)
        override fun clear() = apply { clear = true }
        override fun apply() { check(commit()) { "无法保存 ADMH 设置" } }
        override fun commit(): Boolean {
            val changed: Set<String>
            val callbacks: List<SharedPreferences.OnSharedPreferenceChangeListener>
            synchronized(this@JsonPreferences) {
                val next = if (clear) JSONObject() else JSONObject(data.toString())
                changed = updates.keys + if (clear) data.keys().asSequence().toSet() else emptySet()
                updates.forEach { (k, v) -> if (v == null) next.remove(k) else next.put(k, v) }
                val out = file.startWrite()
                try { out.write(next.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(out) }
                catch (_: java.io.IOException) { file.failWrite(out); return false }
                data = next
                callbacks = listeners.toList()
            }
            val notify = Runnable { changed.forEach { k -> callbacks.forEach { it.onSharedPreferenceChanged(this@JsonPreferences, k) } } }
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) notify.run()
            else android.os.Handler(android.os.Looper.getMainLooper()).post(notify)
            return true
        }
    }
}
