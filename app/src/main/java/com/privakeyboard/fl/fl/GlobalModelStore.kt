package com.privakeyboard.fl.fl

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class GlobalModelSnapshot(
    val version: Int,
    val round: Int,
    val weights: Map<String, Map<String, Float>>,
    val lastSyncAt: Long,
    val acceptedUpdates: Int,
)

class GlobalModelStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("global_model_store", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun load(): GlobalModelSnapshot {
        val rawWeights = prefs.getString(KEY_WEIGHTS, "{}") ?: "{}"
        val type = object : TypeToken<Map<String, Map<String, Number>>>() {}.type
        val parsed = runCatching {
            gson.fromJson<Map<String, Map<String, Number>>>(rawWeights, type)
        }.getOrDefault(emptyMap())

        val normalized = parsed.mapValues { (_, inner) ->
            inner.mapValues { (_, value) -> value.toFloat() }
        }

        return GlobalModelSnapshot(
            version = prefs.getInt(KEY_VERSION, 1),
            round = prefs.getInt(KEY_ROUND, 0),
            weights = normalized,
            lastSyncAt = prefs.getLong(KEY_LAST_SYNC, 0L),
            acceptedUpdates = prefs.getInt(KEY_UPDATES, 0),
        )
    }

    fun save(version: Int, round: Int, weights: Map<String, Map<String, Float>>) {
        prefs.edit()
            .putInt(KEY_VERSION, version)
            .putInt(KEY_ROUND, round)
            .putLong(KEY_LAST_SYNC, System.currentTimeMillis())
            .putInt(KEY_UPDATES, prefs.getInt(KEY_UPDATES, 0) + 1)
            .putString(KEY_WEIGHTS, gson.toJson(weights))
            .apply()
    }

    companion object {
        private const val KEY_VERSION = "version"
        private const val KEY_ROUND = "round"
        private const val KEY_WEIGHTS = "weights"
        private const val KEY_LAST_SYNC = "last_sync"
        private const val KEY_UPDATES = "accepted_updates"
    }
}
