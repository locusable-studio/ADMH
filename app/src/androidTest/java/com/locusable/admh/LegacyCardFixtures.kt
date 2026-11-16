package com.locusable.admh

import android.content.Context
import com.locusable.admh.data.CardRepository

internal object LegacyCardFixtures {
    suspend fun archive(context: Context, id: String) {
        CardRepository.update(context, id) { root ->
            root.put("archived", true)
            root.optJSONArray("cards")?.let { cards ->
                repeat(cards.length()) { cards.getJSONObject(it).put("archived", true) }
            }
        }
    }
}
