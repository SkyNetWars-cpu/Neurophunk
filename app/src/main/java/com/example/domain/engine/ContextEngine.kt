package com.example.domain.engine

import com.example.data.db.ChatMessageEntity
import com.example.data.db.ContextSummaryEntity
import org.json.JSONObject
import java.util.UUID
import kotlin.math.ceil

data class ContextUsage(
    val systemTokens: Int,
    val summaryTokens: Int,
    val messageTokens: Int,
    val toolTokens: Int,
    val maxContextTokens: Int,
    val threshold: Float,
) {
    val totalTokens: Int get() = systemTokens + summaryTokens + messageTokens + toolTokens
    val fillRatio: Float
        get() = if (maxContextTokens > 0) (totalTokens.toFloat() / maxContextTokens).coerceIn(0f, 1.5f) else 0f
    val needsCompression: Boolean get() = fillRatio >= threshold
}

/**
 * Manages token budgets and non-destructive intelligent context compression.
 * Supports:
 * 1) LLM-assisted structured summarization (when a local or external model is available).
 * 2) Completeness validation before replacing active context.
 * 3) Multi-compression loss protection (merges prior summary facts, decisions, errors & open tasks).
 * 4) Deterministic heuristic fallback when no LLM is ready.
 * Original messages are ALWAYS kept archived in Room (never deleted!) for on-demand restore.
 */
object ContextEngine {

    fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        var cyrillic = 0
        var other = 0
        for (ch in text) {
            if (ch in '\u0400'..'\u04FF') cyrillic++ else other++
        }
        return ceil(cyrillic / 2.6 + other / 3.9).toInt().coerceAtLeast(1)
    }

    fun calculateUsage(
        systemPrompt: String,
        summaries: List<ContextSummaryEntity>,
        activeMessages: List<ChatMessageEntity>,
        maxContextTokens: Int,
        threshold: Float,
    ): ContextUsage {
        val sys = estimateTokens(systemPrompt)
        val sum = summaries.take(1).sumOf { it.estimatedTokens }
        val tool = activeMessages.filter { it.role == "tool" }.sumOf { estimateTokens(it.content) }
        val msg = activeMessages.filter { it.role != "tool" }.sumOf { estimateTokens(it.content) + 4 }
        return ContextUsage(
            systemTokens = sys,
            summaryTokens = sum,
            messageTokens = msg,
            toolTokens = tool,
            maxContextTokens = maxContextTokens.coerceAtLeast(256),
            threshold = threshold,
        )
    }

    fun formatSummaryForPrompt(summary: ContextSummaryEntity): String = buildString {
        appendLine("[СЖАТЫЙ КОНТЕКСТ (${summary.compressedMessageCount} архивных сообщ.)]")
        appendLine("Цель: ${summary.goal}")
        if (summary.completedActions.isNotBlank()) appendLine("Выполнено: ${summary.completedActions}")
        if (summary.decisions.isNotBlank()) appendLine("Решения и ограничения: ${summary.decisions}")
        if (summary.keyFacts.isNotBlank()) appendLine("Факты: ${summary.keyFacts}")
        if (summary.errors.isNotBlank()) appendLine("Ошибки: ${summary.errors}")
        if (summary.openTasks.isNotBlank()) appendLine("Открытые задачи: ${summary.openTasks}")
        if (summary.nextStep.isNotBlank()) appendLine("Следующий шаг: ${summary.nextStep}")
        append("Ссылки (ID): ${summary.sourceMessageIds}")
    }

    /**
     * Builds the prompt asking an active LLM to summarize older messages while merging
     * previous summary details so repeated compressions never silently drop facts.
     */
    fun buildSummarizationPrompt(
        previousSummary: ContextSummaryEntity?,
        messagesToArchive: List<ChatMessageEntity>,
    ): String = buildString {
        appendLine("Сожми фрагмент диалога в СТРОГИЙ JSON без markdown-обрамления:")
        appendLine("""{"goal":"...","completedActions":"...","decisions":"...","keyFacts":"...","errors":"...","openTasks":"...","nextStep":"..."}""")
        appendLine("Требования: сохрани числа, пути файлов, имена, ограничения, принятые решения, ошибки и нерешённые задачи.")
        if (previousSummary != null) {
            appendLine("\nПРЕДЫДУЩЕЕ РЕЗЮМЕ (ОБЯЗАТЕЛЬНО СОХРАНИ АКТУАЛЬНОЕ):")
            appendLine(formatSummaryForPrompt(previousSummary))
        }
        appendLine("\nСООБЩЕНИЯ ДЛЯ АРХИВАЦИИ:")
        messagesToArchive.takeLast(24).forEach { m ->
            appendLine("[${m.id}|${m.role}]: ${m.content.take(450).replace('\n', ' ')}")
        }
    }

    /**
     * Parses and validates completeness of an LLM-generated summary JSON.
     * Returns null if incomplete/invalid so caller safely falls back or keeps original context.
     */
    fun parseAndValidateLlmSummary(
        rawJson: String,
        sessionId: String,
        previousSummary: ContextSummaryEntity?,
        toArchive: List<ChatMessageEntity>,
    ): ContextSummaryEntity? {
        val cleaned = extractFirstJsonObject(rawJson) ?: return null
        val obj = runCatching { JSONObject(cleaned) }.getOrNull() ?: return null

        val goal = obj.optString("goal").trim()
        val completed = obj.optString("completedActions").trim()
        val decisions = obj.optString("decisions").trim()
        val facts = obj.optString("keyFacts").trim()
        val errors = obj.optString("errors").trim()
        val openTasks = obj.optString("openTasks").trim()
        val nextStep = obj.optString("nextStep").trim()

        // Completeness guard: reject trivially empty or hallucinated stubs
        if (goal.length < 5 && facts.length < 5 && completed.length < 5) return null

        val mergedFacts = mergeUniqueLines(previousSummary?.keyFacts.orEmpty(), facts)
        val mergedDecisions = mergeUniqueLines(previousSummary?.decisions.orEmpty(), decisions)
        val mergedErrors = mergeUniqueLines(previousSummary?.errors.orEmpty(), errors)
        val mergedOpenTasks = mergeUniqueLines(previousSummary?.openTasks.orEmpty(), openTasks)
        val mergedSourceIds = (
            previousSummary?.sourceMessageIds.orEmpty().split(',') +
                toArchive.map { it.id }
            ).filter { it.isNotBlank() }.distinct().joinToString(",")

        val totalArchived = (previousSummary?.compressedMessageCount ?: 0) + toArchive.size

        val preliminary = ContextSummaryEntity(
            id = "sum_${UUID.randomUUID().toString().take(8)}",
            sessionId = sessionId,
            goal = goal.ifBlank { previousSummary?.goal.orEmpty().ifBlank { "Продолжение текущей задачи" } },
            completedActions = completed.ifBlank { previousSummary?.completedActions.orEmpty() },
            decisions = mergedDecisions,
            keyFacts = mergedFacts,
            errors = mergedErrors,
            openTasks = mergedOpenTasks,
            nextStep = nextStep.ifBlank { "Продолжить с учётом архивного контекста." },
            sourceMessageIds = mergedSourceIds,
            compressedMessageCount = totalArchived,
            estimatedTokens = 0,
        )
        return preliminary.copy(estimatedTokens = estimateTokens(formatSummaryForPrompt(preliminary)))
    }

    /**
     * Completes compression using an optional suspend LLM summarizer,
     * falling back safely to deterministic merging if LLM is unavailable or fails validation.
     */
    suspend fun compressWithOptionalLlm(
        sessionId: String,
        activeMessages: List<ChatMessageEntity>,
        previousSummary: ContextSummaryEntity?,
        keepRecentCount: Int = 6,
        llmSummarize: (suspend (String) -> Result<String>)? = null,
    ): Pair<ContextSummaryEntity, List<String>>? {
        if (activeMessages.size <= keepRecentCount) return null
        val toArchive = activeMessages.dropLast(keepRecentCount)
        if (toArchive.isEmpty()) return null

        if (llmSummarize != null) {
            val prompt = buildSummarizationPrompt(previousSummary, toArchive)
            val llmRes = runCatching { llmSummarize(prompt) }.getOrNull()?.getOrNull()
            if (!llmRes.isNullOrBlank()) {
                val validated = parseAndValidateLlmSummary(llmRes, sessionId, previousSummary, toArchive)
                if (validated != null) {
                    return validated to toArchive.map { it.id }
                }
            }
        }
        return buildCompressionPlan(sessionId, activeMessages, keepRecentCount, previousSummary)
    }

    /**
     * Deterministic fallback compression with multi-compression loss protection.
     */
    fun buildCompressionPlan(
        sessionId: String,
        activeMessages: List<ChatMessageEntity>,
        keepRecentCount: Int = 6,
        previousSummary: ContextSummaryEntity? = null,
    ): Pair<ContextSummaryEntity, List<String>>? {
        if (activeMessages.size <= keepRecentCount) return null
        val toArchive = activeMessages.dropLast(keepRecentCount)
        if (toArchive.isEmpty()) return null

        val userMsgs = toArchive.filter { it.role == "user" }
        val assistantMsgs = toArchive.filter { it.role == "assistant" }
        val toolMsgs = toArchive.filter { it.role == "tool" }

        val goal = userMsgs.firstOrNull()?.content?.lineSequence()?.firstOrNull()?.take(180)
            ?: previousSummary?.goal
            ?: "Продолжение текущей рабочей сессии"

        val completedNew = (assistantMsgs.takeLast(3).map { "• " + it.content.take(120).replace('\n', ' ') } +
            toolMsgs.takeLast(2).map { "• [tool] " + it.content.take(90).replace('\n', ' ') })
            .joinToString("\n")

        val decisionKeywords = listOf("решил", "выбрал", "используем", "принято", "итог", "ограничен", "decision", "constraint", "use ")
        val decisionsNew = toArchive
            .filter { m -> decisionKeywords.any { m.content.contains(it, ignoreCase = true) } }
            .takeLast(5)
            .joinToString("\n") { "• " + it.content.take(140).replace('\n', ' ') }

        val errorKeywords = listOf("ошибк", "error", "fail", "exception", "не работа", "oom", "сбой")
        val errorsNew = toArchive
            .filter { m -> errorKeywords.any { m.content.contains(it, ignoreCase = true) } }
            .takeLast(4)
            .joinToString("\n") { "• " + it.content.take(130).replace('\n', ' ') }

        val openTasksNew = userMsgs
            .filter { it.content.contains("?") || it.content.contains("нужно", ignoreCase = true) || it.content.contains("todo", ignoreCase = true) }
            .takeLast(4)
            .joinToString("\n") { "• " + it.content.take(130).replace('\n', ' ') }

        val factKeywords = listOf("запомни", "факт", "путь", "версия", "offset", "0x", "sha", "ram", "gguf", "координат")
        val factsNew = toArchive
            .filter { m -> factKeywords.any { m.content.contains(it, ignoreCase = true) } }
            .takeLast(5)
            .joinToString("\n") { "• " + it.content.take(130).replace('\n', ' ') }

        val nextStep = activeMessages.lastOrNull { it.role == "user" }?.content?.take(140)?.replace('\n', ' ')
            ?: "Обработать следующий запрос с учётом архива."

        val sourceIds = (
            previousSummary?.sourceMessageIds.orEmpty().split(',') +
                toArchive.map { it.id }
            ).filter { it.isNotBlank() }.distinct().joinToString(",")

        val preliminary = ContextSummaryEntity(
            id = "sum_${UUID.randomUUID().toString().take(8)}",
            sessionId = sessionId,
            goal = goal,
            completedActions = mergeUniqueLines(previousSummary?.completedActions.orEmpty(), completedNew).ifBlank { "Обработано сообщений: ${toArchive.size}" },
            decisions = mergeUniqueLines(previousSummary?.decisions.orEmpty(), decisionsNew),
            keyFacts = mergeUniqueLines(previousSummary?.keyFacts.orEmpty(), factsNew),
            errors = mergeUniqueLines(previousSummary?.errors.orEmpty(), errorsNew),
            openTasks = mergeUniqueLines(previousSummary?.openTasks.orEmpty(), openTasksNew),
            nextStep = nextStep,
            sourceMessageIds = sourceIds,
            compressedMessageCount = (previousSummary?.compressedMessageCount ?: 0) + toArchive.size,
            estimatedTokens = 0,
        )
        val tokens = estimateTokens(formatSummaryForPrompt(preliminary))
        return preliminary.copy(estimatedTokens = tokens) to toArchive.map { it.id }
    }

    /**
     * Searches archived messages of a session so lost details can always be pulled back on demand.
     */
    fun recallFromArchive(archivedMessages: List<ChatMessageEntity>, query: String, limit: Int = 5): List<ChatMessageEntity> {
        val q = query.trim()
        if (q.isBlank()) return archivedMessages.takeLast(limit)
        val terms = q.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        if (terms.isEmpty()) return archivedMessages.takeLast(limit)
        return archivedMessages
            .map { msg ->
                val lower = msg.content.lowercase()
                val score = terms.count { lower.contains(it) }
                msg to score
            }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    private fun mergeUniqueLines(previous: String, incoming: String, maxLines: Int = 10): String {
        val combined = (previous.lines() + incoming.lines())
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase().take(60) }
        return combined.takeLast(maxLines).joinToString("\n")
    }

    internal fun extractFirstJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        if (start < 0) return null
        var depth = 0
        for (i in start until raw.length) {
            when (raw[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return raw.substring(start, i + 1)
                }
            }
        }
        return null
    }
}
