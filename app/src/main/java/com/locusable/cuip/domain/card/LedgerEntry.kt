package com.locusable.cuip.domain.card

import java.math.BigDecimal
import java.util.Currency
import org.json.JSONArray
import org.json.JSONObject

data class LedgerEntry(
    val amount: String,
    val direction: String,
    val currency: String = "CNY",
    val people: List<String> = emptyList(),
    val items: List<String> = emptyList()
) {
    init {
        require(amount.matches(Regex("[0-9]{1,12}(\\.[0-9]{1,2})?")) && BigDecimal(amount).signum() > 0)
        require(direction == "income" || direction == "expense")
        require(currency.matches(Regex("[A-Z]{3}")))
        Currency.getInstance(currency)
    }

    val typeLabel: String get() = if (direction == "income") "收入" else "支出"
    val amountLabel: String get() = (if (direction == "income") "+" else "−") +
        (if (currency == "CNY") "¥" else "$currency ") + BigDecimal(amount).setScale(2).toPlainString()

    fun toJson(): JSONObject = JSONObject().put("amount", amount).put("direction", direction)
        .put("currency", currency).put("people", JSONArray(people)).put("items", JSONArray(items))

    companion object {
        fun fromJson(json: JSONObject): LedgerEntry {
            fun strings(key: String): List<String> {
                val array = json.getJSONArray(key)
                require(array.length() <= 20)
                return (0 until array.length()).map {
                    require(array.get(it) is String)
                    array.getString(it).trim().also { value -> require(value.isNotEmpty() && value.length <= 200) }
                }.distinct()
            }
            require(json.get("amount") is String && json.get("direction") is String && json.get("currency") is String)
            return LedgerEntry(json.getString("amount"), json.getString("direction"), json.getString("currency"),
                strings("people"), strings("items"))
        }

        fun read(record: JSONObject?): LedgerEntry? {
            val entry = record?.optJSONObject("ledgerEntry") ?: return null
            return runCatching { fromJson(entry) }.getOrNull()
        }
    }
}
