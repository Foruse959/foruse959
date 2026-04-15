package com.privakeyboard.fl.data

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "bigrams",
    primaryKeys = ["prevWord", "nextWord"],
    indices = [Index(value = ["prevWord"]), Index(value = ["nextWord"])],
)
data class BigramEntity(
    val prevWord: String,
    val nextWord: String,
    val count: Int,
    val positiveFeedback: Int = 0,
    val negativeFeedback: Int = 0,
    val updatedAt: Long = System.currentTimeMillis(),
)
