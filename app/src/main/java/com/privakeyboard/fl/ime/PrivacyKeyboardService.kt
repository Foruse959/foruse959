package com.privakeyboard.fl.ime

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.inputmethodservice.Keyboard
import android.inputmethodservice.KeyboardView
import android.net.Uri
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.privakeyboard.fl.R
import com.privakeyboard.fl.core.AppContainer
import com.privakeyboard.fl.fl.FederatedSyncScheduler
import com.privakeyboard.fl.fl.TypingSyncCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class KeyboardPalette(
    val panelStart: String,
    val panelEnd: String,
    val chipColor: String,
    val chipBorder: String,
    val chipText: String,
    val scrimAlpha: Float,
)

class PrivacyKeyboardService : InputMethodService(), KeyboardView.OnKeyboardActionListener {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var inputRoot: LinearLayout
    private lateinit var keyboardBackgroundImage: ImageView
    private lateinit var keyboardOverlayScrim: View
    private lateinit var keyboardView: KeyboardView
    private lateinit var alphaKeyboard: Keyboard
    private lateinit var symbolKeyboard: Keyboard
    private lateinit var activeKeyboard: Keyboard
    private lateinit var suggestionViews: List<TextView>
    private lateinit var feedbackUp: ImageButton
    private lateinit var feedbackDown: ImageButton

    private val composing = StringBuilder()
    private var previousWord: String = ""
    private var capsEnabled: Boolean = false
    private var showingSymbols: Boolean = false

    private var lastAcceptedSuggestion: String? = null
    private var lastAcceptedContextWord: String? = null
    private var suggestionStartAtMs: Long = 0L

    private val palettes: Map<String, KeyboardPalette> = mapOf(
        "ocean" to KeyboardPalette(
            panelStart = "#EAF4FF",
            panelEnd = "#FFFFFF",
            chipColor = "#DCEEFF",
            chipBorder = "#B4D7FF",
            chipText = "#11304D",
            scrimAlpha = 0.22f,
        ),
        "sunset" to KeyboardPalette(
            panelStart = "#FFF1E5",
            panelEnd = "#FFF9F2",
            chipColor = "#FFE3CC",
            chipBorder = "#FFC69E",
            chipText = "#4D2B12",
            scrimAlpha = 0.2f,
        ),
        "mint" to KeyboardPalette(
            panelStart = "#E8FFF4",
            panelEnd = "#F8FFF9",
            chipColor = "#D3F9E5",
            chipBorder = "#9FE7C6",
            chipText = "#103A2B",
            scrimAlpha = 0.2f,
        ),
    )

    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.input_view, null)
        inputRoot = view.findViewById(R.id.inputRoot)
        keyboardBackgroundImage = view.findViewById(R.id.keyboardBackgroundImage)
        keyboardOverlayScrim = view.findViewById(R.id.keyboardOverlayScrim)
        keyboardView = view.findViewById(R.id.keyboardView)
        alphaKeyboard = Keyboard(this, R.xml.qwerty)
        symbolKeyboard = Keyboard(this, R.xml.symbols)
        activeKeyboard = alphaKeyboard

        keyboardView.keyboard = activeKeyboard
        keyboardView.isPreviewEnabled = false
        keyboardView.setOnKeyboardActionListener(this)

        suggestionViews = listOf(
            view.findViewById(R.id.suggestionOne),
            view.findViewById(R.id.suggestionTwo),
            view.findViewById(R.id.suggestionThree),
        )

        suggestionViews.forEach { chip ->
            chip.setOnClickListener {
                val selected = chip.text?.toString().orEmpty()
                if (selected.isNotBlank()) {
                    acceptSuggestion(selected)
                }
            }
        }

        feedbackUp = view.findViewById(R.id.feedbackUp)
        feedbackDown = view.findViewById(R.id.feedbackDown)

        feedbackUp.setOnClickListener {
            sendFeedback(true)
        }
        feedbackDown.setOnClickListener {
            sendFeedback(false)
        }

        serviceScope.launch {
            AppContainer.suggestionEngine(applicationContext).ensureBootstrapData()
        }

        applyAppearanceFromSettings()

        clearSuggestionRow()
        return view
    }

    override fun onStartInput(attribute: android.view.inputmethod.EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        composing.clear()
        previousWord = ""
        showingSymbols = false
        capsEnabled = false
        if (::keyboardView.isInitialized && ::alphaKeyboard.isInitialized) {
            activeKeyboard = alphaKeyboard
            keyboardView.keyboard = activeKeyboard
            keyboardView.invalidateAllKeys()
        }
        applyAppearanceFromSettings()
        clearSuggestionRow()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onKey(primaryCode: Int, keyCodes: IntArray?) {
        val input = currentInputConnection ?: return
        when (primaryCode) {
            Keyboard.KEYCODE_DELETE -> handleBackspace()
            Keyboard.KEYCODE_SHIFT -> toggleShift()
            Keyboard.KEYCODE_MODE_CHANGE -> toggleKeyboardMode()
            Keyboard.KEYCODE_DONE, 10 -> commitSeparator("\n")
            -101 -> showKeyboardPicker()
            32 -> commitSeparator(" ")
            44 -> commitSeparator(",")
            46 -> commitSeparator(".")
            else -> {
                val rawChar = primaryCode.toChar()
                val charCode = if (!showingSymbols && capsEnabled) rawChar.uppercaseChar() else rawChar
                if (charCode.isLetter() || charCode == '\'') {
                    composing.append(charCode)
                    input.setComposingText(composing, 1)
                    updateSuggestions()
                } else {
                    commitSymbol(charCode.toString())
                }
            }
        }
    }

    private fun handleBackspace() {
        val input = currentInputConnection ?: return
        if (composing.isNotEmpty()) {
            composing.deleteCharAt(composing.lastIndex)
            if (composing.isEmpty()) {
                input.finishComposingText()
                clearSuggestionRow()
            } else {
                input.setComposingText(composing, 1)
                updateSuggestions()
            }
        } else {
            input.deleteSurroundingText(1, 0)
        }
    }

    private fun toggleShift() {
        if (showingSymbols) return
        if (!::activeKeyboard.isInitialized || !::keyboardView.isInitialized) return
        capsEnabled = !capsEnabled
        activeKeyboard.isShifted = capsEnabled
        keyboardView.invalidateAllKeys()
    }

    private fun toggleKeyboardMode() {
        if (!::keyboardView.isInitialized || !::alphaKeyboard.isInitialized || !::symbolKeyboard.isInitialized) {
            return
        }
        showingSymbols = !showingSymbols
        activeKeyboard = if (showingSymbols) symbolKeyboard else alphaKeyboard
        activeKeyboard.isShifted = false
        capsEnabled = false
        keyboardView.keyboard = activeKeyboard
        keyboardView.invalidateAllKeys()
    }

    private fun showKeyboardPicker() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.showInputMethodPicker()
    }

    private fun commitCurrentWordIfAny(): Boolean {
        val input = currentInputConnection ?: return false
        val typedWord = composing.toString().trim()
        if (typedWord.isBlank()) {
            composing.clear()
            input.finishComposingText()
            return false
        }

        input.commitText(typedWord, 1)
        val normalized = normalizeWord(typedWord)
        val contextBeforeCommit = resolveContextFromEditor(excludeComposing = typedWord.length)
            .ifBlank { previousWord }
        if (contextBeforeCommit.isNotBlank()) {
            serviceScope.launch {
                AppContainer.suggestionEngine(applicationContext).learnTransition(contextBeforeCommit, normalized)
            }
        }
        previousWord = normalized
        composing.clear()
        input.finishComposingText()
        trackTypingBurstSync()
        return true
    }

    private fun commitSeparator(separator: String) {
        val input = currentInputConnection ?: return
        commitCurrentWordIfAny()
        input.commitText(separator, 1)

        if (separator == "\n" || separator == "." || separator == "!" || separator == "?") {
            previousWord = ""
        }

        updateSuggestions()
    }

    private fun commitSymbol(symbol: String) {
        val input = currentInputConnection ?: return
        if (composing.isNotEmpty()) {
            commitCurrentWordIfAny()
        }
        input.commitText(symbol, 1)
        if (symbol == "!" || symbol == "?" || symbol == "\n") {
            previousWord = ""
        }
        updateSuggestions()
    }

    private fun updateSuggestions() {
        if (!::suggestionViews.isInitialized) return

        val context = resolveContextFromEditor(excludeComposing = composing.length)
            .ifBlank { normalizeWord(previousWord) }
        val prefix = normalizeWord(composing.toString())

        suggestionStartAtMs = System.currentTimeMillis()
        serviceScope.launch {
            val engine = AppContainer.suggestionEngine(applicationContext)
            engine.ensureBootstrapData()
            val suggestions = engine
                .suggestions(previousWord = context, prefix = prefix, limit = 3)
            bindSuggestionRow(suggestions)
        }
    }

    private fun acceptSuggestion(suggestion: String) {
        val input = currentInputConnection ?: return
        val normalizedSuggestion = normalizeWord(suggestion)
        if (normalizedSuggestion.isBlank()) {
            return
        }

        val contextBefore = resolveContextFromEditor(excludeComposing = composing.length)
            .ifBlank { previousWord }
        if (composing.isNotEmpty()) {
            input.deleteSurroundingText(composing.length, 0)
        }

        input.commitText("$normalizedSuggestion ", 1)
        composing.clear()

        if (contextBefore.isNotBlank()) {
            serviceScope.launch {
                val engine = AppContainer.suggestionEngine(applicationContext)
                engine.learnTransition(contextBefore, normalizedSuggestion)
                val latency = (System.currentTimeMillis() - suggestionStartAtMs).toInt().coerceAtLeast(0)
                val modelVersion = AppContainer.globalModelStore(applicationContext).load().version
                engine.recordMetric(acceptedSuggestion = true, latencyMs = latency, modelVersion = modelVersion)
            }
        }

        trackTypingBurstSync()

        lastAcceptedSuggestion = normalizedSuggestion
        lastAcceptedContextWord = contextBefore
        previousWord = normalizedSuggestion
        updateSuggestions()
    }

    private fun sendFeedback(positive: Boolean) {
        val suggestion = lastAcceptedSuggestion
        val contextWord = lastAcceptedContextWord
        if (suggestion.isNullOrBlank() || contextWord.isNullOrBlank()) {
            return
        }

        serviceScope.launch {
            AppContainer.suggestionEngine(applicationContext).recordFeedback(
                previousWord = contextWord,
                suggestion = suggestion,
                positive = positive,
            )
        }
        val message = if (positive) "Suggestion liked" else "Suggestion disliked"
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun bindSuggestionRow(suggestions: List<String>) {
        if (!::suggestionViews.isInitialized) return
        suggestionViews.forEachIndexed { index, view ->
            val text = suggestions.getOrNull(index).orEmpty()
            view.text = text
            view.visibility = if (text.isBlank()) View.INVISIBLE else View.VISIBLE
        }
    }

    private fun clearSuggestionRow() {
        if (!::suggestionViews.isInitialized) return
        suggestionViews.forEach {
            it.text = ""
            it.visibility = View.INVISIBLE
        }
    }

    private fun normalizeWord(raw: String): String {
        return raw.trim().lowercase().replace(Regex("[^a-z']"), "")
    }

    private fun resolveContextFromEditor(excludeComposing: Int): String {
        val input = currentInputConnection ?: return ""
        val beforeCursor = input.getTextBeforeCursor(120, 0)?.toString().orEmpty()
        if (beforeCursor.isBlank()) {
            return ""
        }

        val source = if (excludeComposing > 0 && beforeCursor.length > excludeComposing) {
            beforeCursor.dropLast(excludeComposing)
        } else if (excludeComposing > 0) {
            ""
        } else {
            beforeCursor
        }

        if (source.isBlank()) {
            return ""
        }

        val match = Regex("([a-zA-Z']+)[^a-zA-Z']*$").find(source)
        return normalizeWord(match?.groupValues?.getOrNull(1).orEmpty())
    }

    private fun trackTypingBurstSync() {
        serviceScope.launch(Dispatchers.IO) {
            val settings = AppContainer.settingsRepository(applicationContext).getSettings()
            if (!settings.federatedEnabled || !settings.autoSyncOnTypingBurst) {
                TypingSyncCoordinator.reset(applicationContext)
                return@launch
            }

            val shouldSync = TypingSyncCoordinator.registerCommittedWord(
                context = applicationContext,
                threshold = settings.typingSyncWordThreshold,
            )
            if (shouldSync) {
                FederatedSyncScheduler.triggerNow(applicationContext, settings)
            }
        }
    }

    private fun applyAppearanceFromSettings() {
        if (!::inputRoot.isInitialized || !::keyboardBackgroundImage.isInitialized || !::keyboardOverlayScrim.isInitialized) {
            return
        }
        if (!::suggestionViews.isInitialized || !::feedbackUp.isInitialized || !::feedbackDown.isInitialized) {
            return
        }
        serviceScope.launch(Dispatchers.IO) {
            val settings = AppContainer.settingsRepository(applicationContext).getSettings()
            withContext(Dispatchers.Main) {
                applyTheme(settings.keyboardTheme)
                applyOverlayImage(settings.keyboardOverlayImageUri)
            }
        }
    }

    private fun applyTheme(theme: String) {
        val palette = palettes[theme] ?: palettes.getValue("ocean")

        val panel = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                Color.parseColor(palette.panelStart),
                Color.parseColor(palette.panelEnd),
            ),
        ).apply {
            cornerRadius = 16f
        }
        inputRoot.background = panel

        val chipTextColor = Color.parseColor(palette.chipText)
        suggestionViews.forEach { chip ->
            chip.setTextColor(chipTextColor)
            chip.background = chipDrawable(palette)
        }
        feedbackUp.background = chipDrawable(palette)
        feedbackDown.background = chipDrawable(palette)
        keyboardOverlayScrim.alpha = palette.scrimAlpha
    }

    private fun chipDrawable(palette: KeyboardPalette): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f
            setColor(Color.parseColor(palette.chipColor))
            setStroke(1, Color.parseColor(palette.chipBorder))
        }
    }

    private fun applyOverlayImage(uriValue: String) {
        if (uriValue.isBlank()) {
            keyboardBackgroundImage.setImageDrawable(null)
            keyboardBackgroundImage.visibility = View.GONE
            return
        }

        val result = runCatching {
            keyboardBackgroundImage.setImageURI(Uri.parse(uriValue))
        }
        if (result.isSuccess) {
            keyboardBackgroundImage.alpha = 0.23f
            keyboardBackgroundImage.visibility = View.VISIBLE
        } else {
            keyboardBackgroundImage.setImageDrawable(null)
            keyboardBackgroundImage.visibility = View.GONE
        }
    }

    override fun onPress(primaryCode: Int) = Unit

    override fun onRelease(primaryCode: Int) = Unit

    override fun onText(text: CharSequence?) = Unit

    override fun swipeLeft() = Unit

    override fun swipeRight() = Unit

    override fun swipeDown() = Unit

    override fun swipeUp() = Unit
}
