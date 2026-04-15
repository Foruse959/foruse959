package com.privakeyboard.fl.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface KeyboardDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBigram(entity: BigramEntity): Long

    @Query(
        """
        UPDATE bigrams
        SET count = count + :delta,
            updatedAt = :updatedAt
        WHERE prevWord = :prevWord AND nextWord = :nextWord
        """,
    )
    suspend fun incrementBigram(
        prevWord: String,
        nextWord: String,
        delta: Int,
        updatedAt: Long = System.currentTimeMillis(),
    )

    suspend fun upsertAndIncrementBigram(prevWord: String, nextWord: String, delta: Int = 1) {
        val insertResult = insertBigram(
            BigramEntity(
                prevWord = prevWord,
                nextWord = nextWord,
                count = delta,
            ),
        )
        if (insertResult == -1L) {
            incrementBigram(prevWord = prevWord, nextWord = nextWord, delta = delta)
        }
    }

    @Query(
        """
        UPDATE bigrams
        SET positiveFeedback = positiveFeedback + :positive,
            negativeFeedback = negativeFeedback + :negative,
            updatedAt = :updatedAt
        WHERE prevWord = :prevWord AND nextWord = :nextWord
        """,
    )
    suspend fun applyFeedback(
        prevWord: String,
        nextWord: String,
        positive: Int,
        negative: Int,
        updatedAt: Long = System.currentTimeMillis(),
    )

    @Query(
        """
        SELECT *
        FROM bigrams
        WHERE prevWord = :prevWord
          AND nextWord LIKE :prefix || '%'
        ORDER BY (count + (positiveFeedback * 2) - (negativeFeedback * 2)) DESC,
                 updatedAt DESC
        LIMIT :limit
        """,
    )
    suspend fun topSuggestions(
        prevWord: String,
        prefix: String,
        limit: Int,
    ): List<BigramEntity>

    @Query("SELECT * FROM bigrams ORDER BY count DESC LIMIT :limit")
    suspend fun topBigrams(limit: Int): List<BigramEntity>

    @Query("SELECT * FROM bigrams")
    suspend fun allBigrams(): List<BigramEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMetric(entity: TypingMetricEntity)

    @Query("SELECT COUNT(*) FROM metrics")
    suspend fun totalMetricCount(): Int

    @Query("SELECT COUNT(*) FROM metrics WHERE acceptedSuggestion = 1")
    suspend fun acceptedSuggestionCount(): Int

    @Query("SELECT AVG(latencyMs) FROM metrics")
    suspend fun averageLatencyMs(): Float?
}
