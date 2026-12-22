package com.example.domain.engine

import com.example.data.db.FeedbackRuleEntity
import com.example.data.repository.WorkstationRepository
import java.util.UUID

/**
 * Feedback Learning engine:
 * Detects user corrections, extracts structured rules, locates related/contradicting
 * memory entries via FTS5, and stores test examples without altering model weights.
 */
class FeedbackLearningEngine(private val repository: WorkstationRepository) {

    private val correctionTriggers = listOf(
        "неправильно", "ошибаешься", "ошибка", "исправь", "на самом деле",
        "не так", "wrong", "correction", "actually", "запомни правило"
    )

    fun isLikelyCorrection(userText: String): Boolean {
        val lower = userText.lowercase()
        return correctionTriggers.any { lower.contains(it) }
    }

    suspend fun recordCorrection(
        originalMistake: String,
        userCorrection: String,
        testExample: String = "",
        projectId: String = "default_project",
    ): FeedbackRuleEntity {
        val normalizedRule = userCorrection.trim()
        val keywords = normalizedRule
            .split(Regex("\\s+"))
            .filter { it.length >= 4 }
            .take(5)
            .joinToString(" ")

        val related = if (keywords.isNotBlank()) {
            repository.searchMemoryFts(keywords)
        } else emptyList()

        val contradictionNote = if (related.isNotEmpty()) {
            "Найдено связанных записей памяти: ${related.size}. Проверьте возможные противоречия (${related.take(2).joinToString { it.id }})."
        } else ""

        val rule = FeedbackRuleEntity(
            id = "fb_${UUID.randomUUID().toString().take(8)}",
            triggerPattern = keywords,
            correctionRule = normalizedRule,
            originalMistake = originalMistake.trim().take(300),
            testExample = testExample.trim().ifBlank { "Проверка: при упоминании «$keywords» применять правило." },
            relatedMemoryIds = related.joinToString(",") { it.id },
            contradictionNote = contradictionNote,
            isActive = true,
        )
        repository.upsertFeedbackRule(rule)

        // Also store in error memory for long-term retrieval
        repository.remember(
            content = "Исправление: $normalizedRule (ранее: ${originalMistake.take(120)})",
            category = "error",
            source = "feedback_learning",
            projectId = projectId,
            confidence = 0.95f,
            status = "verified",
            evidenceRefs = rule.id,
        )

        // Add verified example into Learning Pipeline JSONL store
        repository.addVerifiedDatasetEntry(
            instruction = testExample.ifBlank { originalMistake.ifBlank { "Примени правило" } },
            output = normalizedRule,
            correctionNote = originalMistake.take(200),
            source = "feedback_correction",
        )
        return rule
    }
}
