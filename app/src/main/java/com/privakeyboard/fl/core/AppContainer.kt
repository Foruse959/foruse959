package com.privakeyboard.fl.core

import android.content.Context
import com.privakeyboard.fl.data.AppDatabase
import com.privakeyboard.fl.data.SettingsRepository
import com.privakeyboard.fl.engine.SuggestionEngine
import com.privakeyboard.fl.fl.GlobalModelStore

object AppContainer {
    @Volatile
    private var settingsRepository: SettingsRepository? = null

    @Volatile
    private var globalModelStore: GlobalModelStore? = null

    @Volatile
    private var suggestionEngine: SuggestionEngine? = null

    fun settingsRepository(context: Context): SettingsRepository {
        return settingsRepository ?: synchronized(this) {
            settingsRepository ?: SettingsRepository(context.applicationContext).also { settingsRepository = it }
        }
    }

    fun globalModelStore(context: Context): GlobalModelStore {
        return globalModelStore ?: synchronized(this) {
            globalModelStore ?: GlobalModelStore(context.applicationContext).also { globalModelStore = it }
        }
    }

    fun suggestionEngine(context: Context): SuggestionEngine {
        return suggestionEngine ?: synchronized(this) {
            suggestionEngine ?: SuggestionEngine(
                dao = AppDatabase.get(context.applicationContext).keyboardDao(),
                globalModelStore = globalModelStore(context.applicationContext),
            ).also { suggestionEngine = it }
        }
    }

    fun database(context: Context) = AppDatabase.get(context.applicationContext)
}
