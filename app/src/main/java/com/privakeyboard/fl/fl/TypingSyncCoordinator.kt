package com.privakeyboard.fl.fl

import android.content.Context

object TypingSyncCoordinator {
    private const val PREFS_NAME = "typing_sync_state"
    private const val KEY_WORDS_SINCE_SYNC = "words_since_sync"

    fun registerCommittedWord(context: Context, threshold: Int): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val nextCount = (prefs.getInt(KEY_WORDS_SINCE_SYNC, 0) + 1).coerceAtLeast(0)
        val safeThreshold = threshold.coerceIn(5, 200)

        return if (nextCount >= safeThreshold) {
            prefs.edit().putInt(KEY_WORDS_SINCE_SYNC, 0).apply()
            true
        } else {
            prefs.edit().putInt(KEY_WORDS_SINCE_SYNC, nextCount).apply()
            false
        }
    }

    fun reset(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_WORDS_SINCE_SYNC, 0)
            .apply()
    }
}
