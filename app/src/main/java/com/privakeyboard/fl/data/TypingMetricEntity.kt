package com.privakeyboard.fl.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "metrics")
data class TypingMetricEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val acceptedSuggestion: Boolean,
    val latencyMs: Int,
    val modelVersion: Int,
)
