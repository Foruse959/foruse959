package com.privakeyboard.fl.engine

import com.privakeyboard.fl.data.KeyboardDao
import com.privakeyboard.fl.data.TypingMetricEntity
import com.privakeyboard.fl.fl.GlobalModelStore

private val TOKEN_REGEX = Regex("[a-zA-Z']+")

private val DEFAULT_FREQUENT_WORDS = listOf(
    "the",
    "to",
    "and",
    "you",
    "for",
    "with",
    "that",
    "have",
    "this",
    "from",
    "hello",
    "thanks",
)

private val DEFAULT_CONTEXT_SUGGESTIONS = mapOf(
    "i" to listOf("am", "have", "will", "can"),
    "you" to listOf("are", "can", "will", "should"),
    "we" to listOf("are", "can", "have", "should"),
    "they" to listOf("are", "will", "have", "can"),
    "how" to listOf("are", "to", "can", "do"),
    "thank" to listOf("you", "again", "so", "for"),
    "good" to listOf("morning", "afternoon", "evening", "job"),
    "see" to listOf("you", "this", "that", "it"),
    "let" to listOf("me", "us", "you", "them"),
    "please" to listOf("send", "review", "check", "confirm"),
)

data class SuggestionMetrics(
    val totalEvents: Int,
    val acceptedSuggestions: Int,
    val acceptanceRate: Float,
    val averageLatencyMs: Float,
)

class SuggestionEngine(
    private val dao: KeyboardDao,
    private val globalModelStore: GlobalModelStore,
) {
    @Volatile
    private var bootstrapChecked: Boolean = false

    suspend fun ensureBootstrapData() {
        if (bootstrapChecked) {
            return
        }

        val hasRows = dao.topBigrams(limit = 1).isNotEmpty()
        if (!hasRows) {
            for ((prev, options) in DEFAULT_CONTEXT_SUGGESTIONS) {
                options.forEachIndexed { index, next ->
                    val weight = when (index) {
                        0 -> 4
                        1 -> 3
                        else -> 2
                    }
                    dao.upsertAndIncrementBigram(prevWord = prev, nextWord = normalizeToken(next), delta = weight)
                }
            }
        }
        bootstrapChecked = true
    }

    suspend fun learnCommittedText(text: String) {
        val words = TOKEN_REGEX.findAll(text.lowercase())
            .map { it.value.trim('"', '\'', '.', ',', ';', ':', '!', '?') }
            .filter { it.isNotBlank() }
            .toList()

        learnCommittedWords(words)
    }

    suspend fun learnCommittedWords(words: List<String>) {
        if (words.size < 2) {
            return
        }
        words.zipWithNext().forEach { (prev, next) ->
            learnTransition(prev, next)
        }
    }

    suspend fun learnTransition(prevWord: String, nextWord: String) {
        val prev = normalizeToken(prevWord)
        val next = normalizeToken(nextWord)
        if (prev.isBlank() || next.isBlank()) {
            return
        }
        dao.upsertAndIncrementBigram(prev, next)
    }

    suspend fun suggestions(previousWord: String, prefix: String, limit: Int = 3): List<String> {
        val prev = normalizeToken(previousWord)
        val normalizedPrefix = normalizeToken(prefix)
        if (prev.isBlank()) {
            return defaultPrefixSuggestions(normalizedPrefix, limit)
        }

        val scored = LinkedHashMap<String, Float>()

        dao.topSuggestions(prevWord = prev, prefix = normalizedPrefix, limit = limit * 3)
            .forEach { row ->
                val localScore = row.count + (row.positiveFeedback * 1.5f) - (row.negativeFeedback * 1.5f)
                scored[row.nextWord] = (scored[row.nextWord] ?: 0f) + localScore
            }

        val global = globalModelStore.load().weights[prev].orEmpty()
        global.entries
            .sortedByDescending { it.value }
            .forEach { (candidate, score) ->
                if (normalizedPrefix.isBlank() || candidate.startsWith(normalizedPrefix)) {
                    scored[candidate] = (scored[candidate] ?: 0f) + score * 3.0f
                }
            }

        if (scored.size < limit) {
            DEFAULT_CONTEXT_SUGGESTIONS[prev].orEmpty()
                .map { normalizeToken(it) }
                .filter { it.isNotBlank() }
                .filter { normalizedPrefix.isBlank() || it.startsWith(normalizedPrefix) }
                .forEachIndexed { index, candidate ->
                    scored[candidate] = maxOf(scored[candidate] ?: 0f, 1.2f - (index * 0.15f))
                }
        }

        return scored.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .filter { it.isNotBlank() }
            .take(limit)
    }

    private fun defaultPrefixSuggestions(prefix: String, limit: Int): List<String> {
        val filtered = DEFAULT_FREQUENT_WORDS
            .map { normalizeToken(it) }
            .filter { it.isNotBlank() }
            .filter { prefix.isBlank() || it.startsWith(prefix) }

        return if (filtered.isNotEmpty()) {
            filtered.take(limit)
        } else {
            DEFAULT_FREQUENT_WORDS.take(limit)
        }
    }

    suspend fun recordFeedback(previousWord: String, suggestion: String, positive: Boolean) {
        val prev = normalizeToken(previousWord)
        val next = normalizeToken(suggestion)
        if (prev.isBlank() || next.isBlank()) {
            return
        }
        dao.upsertAndIncrementBigram(prev, next, delta = 0)
        dao.applyFeedback(prevWord = prev, nextWord = next, positive = if (positive) 1 else 0, negative = if (positive) 0 else 1)
    }

    suspend fun buildModelUpdate(maxRows: Int = 1200): Map<String, Map<String, Float>> {
        val rows = dao.topBigrams(maxRows)
        if (rows.isEmpty()) {
            return emptyMap()
        }

        val grouped = rows.groupBy { it.prevWord }
        return grouped.mapValues { (_, entries) ->
            val total = entries.sumOf { it.count.coerceAtLeast(1) }.toFloat().coerceAtLeast(1f)
            entries.associate { row ->
                val score = row.count + (row.positiveFeedback * 1.25f) - row.negativeFeedback
                val normalized = (score.coerceAtLeast(0.1f) / total)
                row.nextWord to normalized
            }
        }
    }

    suspend fun recordMetric(acceptedSuggestion: Boolean, latencyMs: Int, modelVersion: Int) {
        dao.insertMetric(
            TypingMetricEntity(
                acceptedSuggestion = acceptedSuggestion,
                latencyMs = latencyMs.coerceAtLeast(0),
                modelVersion = modelVersion,
            ),
        )
    }

    suspend fun metricsSummary(): SuggestionMetrics {
        val total = dao.totalMetricCount()
        val accepted = dao.acceptedSuggestionCount()
        val latency = dao.averageLatencyMs() ?: 0f
        val rate = if (total == 0) 0f else accepted.toFloat() / total.toFloat()
        return SuggestionMetrics(total, accepted, rate, latency)
    }

    private fun normalizeToken(raw: String): String {
        return raw.trim()
            .lowercase()
            .replace(Regex("[^a-z']"), "")
            .take(24)
    }
}
