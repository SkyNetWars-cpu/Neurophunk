package com.example.data.repository

import androidx.sqlite.db.SimpleSQLiteQuery
import com.example.data.db.ChatMessageEntity
import com.example.data.db.ChatSessionEntity
import com.example.data.db.ContextSummaryEntity
import com.example.data.db.DatasetEntryEntity
import com.example.data.db.DocumentRecordEntity
import com.example.data.db.FeedbackRuleEntity
import com.example.data.db.MemoryEntity
import com.example.data.db.ModelEntity
import com.example.data.db.NexusDatabase
import com.example.data.db.ProjectEntity
import com.example.data.db.ResearchSourceEntity
import com.example.data.db.ResearchTaskEntity
import com.example.data.db.SkillEntity
import com.example.data.db.SystemPromptEntity
import com.example.data.db.WorkerLogEntity
import com.example.data.db.WorkerTaskEntity
import kotlinx.coroutines.flow.Flow
import java.security.MessageDigest
import java.util.UUID

class WorkstationRepository(val db: NexusDatabase) {

    // Projects
    fun observeProjects(): Flow<List<ProjectEntity>> = db.projectDao().observeAll()
    suspend fun upsertProject(project: ProjectEntity) = db.projectDao().upsert(project)
    suspend fun deleteProject(id: String) {
        if (id != "default_project") db.projectDao().deleteById(id)
    }

    // Chat
    fun observeSessions(projectId: String): Flow<List<ChatSessionEntity>> =
        db.chatDao().observeSessions(projectId)

    suspend fun getOrCreateDefaultSession(projectId: String, profileId: String = "profile_general"): ChatSessionEntity {
        val existing = db.chatDao().getAllSessions().firstOrNull { it.projectId == projectId && !it.isCompanionMode }
        if (existing != null) return existing
        val session = ChatSessionEntity(
            id = "sess_${UUID.randomUUID().toString().take(8)}",
            projectId = projectId,
            title = "Новая сессия",
            profileId = profileId,
        )
        db.chatDao().upsertSession(session)
        return session
    }

    suspend fun createSession(
        projectId: String,
        title: String,
        profileId: String = "profile_general",
        modelId: String = "",
        isCompanion: Boolean = false
    ): ChatSessionEntity {
        val session = ChatSessionEntity(
            id = "sess_${UUID.randomUUID().toString().take(8)}",
            projectId = projectId,
            title = title.ifBlank { "Новый диалог" },
            profileId = profileId,
            modelId = modelId,
            isCompanionMode = isCompanion,
        )
        db.chatDao().upsertSession(session)
        return session
    }

    suspend fun upsertSession(session: ChatSessionEntity) = db.chatDao().upsertSession(session)
    suspend fun deleteSession(sessionId: String) {
        db.chatDao().deleteMessagesForSession(sessionId)
        db.chatDao().deleteSummariesForSession(sessionId)
        db.chatDao().deleteSession(sessionId)
    }

    fun observeActiveMessages(sessionId: String): Flow<List<ChatMessageEntity>> =
        db.chatDao().observeActiveMessages(sessionId)

    fun observeAllMessages(sessionId: String): Flow<List<ChatMessageEntity>> =
        db.chatDao().observeAllMessages(sessionId)

    suspend fun getActiveMessages(sessionId: String): List<ChatMessageEntity> =
        db.chatDao().getActiveMessages(sessionId)

    suspend fun getArchivedMessages(sessionId: String): List<ChatMessageEntity> =
        db.chatDao().getArchivedMessages(sessionId)

    suspend fun insertMessage(message: ChatMessageEntity) {
        db.chatDao().insertMessage(message)
        db.chatDao().getSession(message.sessionId)?.let { sess ->
            val updatedTitle = if (sess.title == "Новая сессия" && message.role == "user") {
                message.content.take(42).replace('\n', ' ').trim()
            } else sess.title
            db.chatDao().upsertSession(sess.copy(title = updatedTitle, updatedAt = System.currentTimeMillis()))
        }
    }

    suspend fun archiveMessages(ids: List<String>) {
        if (ids.isNotEmpty()) db.chatDao().archiveMessages(ids)
    }

    suspend fun restoreArchivedMessages(sessionId: String) =
        db.chatDao().restoreArchivedMessages(sessionId)

    suspend fun searchChatHistory(query: String): List<ChatMessageEntity> =
        if (query.isBlank()) emptyList() else db.chatDao().searchMessages(query.trim())

    fun observeSummaries(sessionId: String): Flow<List<ContextSummaryEntity>> =
        db.chatDao().observeSummaries(sessionId)

    suspend fun getSummaries(sessionId: String): List<ContextSummaryEntity> =
        db.chatDao().getSummaries(sessionId)

    suspend fun insertSummary(summary: ContextSummaryEntity) = db.chatDao().insertSummary(summary)

    // Memory (with SQLite FTS5!)
    fun observeMemories(includeArchived: Boolean = false): Flow<List<MemoryEntity>> =
        if (includeArchived) db.memoryDao().observeAll() else db.memoryDao().observeActive()

    suspend fun getAllMemories(): List<MemoryEntity> = db.memoryDao().getAll()

    suspend fun remember(
        content: String,
        category: String = "long_term",
        source: String = "manual",
        projectId: String = "default_project",
        confidence: Float = 0.85f,
        status: String = "verified",
        evidenceRefs: String = "",
    ): MemoryEntity {
        val entity = MemoryEntity(
            id = "mem_${UUID.randomUUID().toString().take(8)}",
            content = content.trim(),
            category = category,
            source = source,
            projectId = projectId,
            confidence = confidence.coerceIn(0f, 1f),
            status = status,
            evidenceRefs = evidenceRefs,
        )
        db.memoryDao().upsert(entity)
        return entity
    }

    suspend fun updateMemory(memory: MemoryEntity) =
        db.memoryDao().upsert(memory.copy(updatedAt = System.currentTimeMillis()))

    suspend fun archiveMemory(id: String) = db.memoryDao().archiveById(id)
    suspend fun restoreMemory(id: String) = db.memoryDao().restoreById(id)
    suspend fun forgetMemory(id: String) = db.memoryDao().deleteById(id)

    /**
     * Uses SQLite FTS5 (with bm25 ranking) or FTS4 unicode61 index when available;
     * gracefully falls back to LIKE on devices without FTS modules.
     */
    suspend fun searchMemoryFts(rawQuery: String, includeArchived: Boolean = false): List<MemoryEntity> {
        val cleaned = rawQuery.trim()
        if (cleaned.isEmpty()) return db.memoryDao().getAll().filter { includeArchived || !it.isArchived }

        val mode = db.ftsMode
        if (mode != NexusDatabase.FtsMode.NONE) {
            val tokens = cleaned
                .split(Regex("\\s+"))
                .map { it.replace(Regex("[^\\p{L}\\p{N}_]"), "") }
                .filter { it.length >= 2 }
            if (tokens.isNotEmpty()) {
                val ftsExpr = if (mode == NexusDatabase.FtsMode.FTS5) {
                    tokens.joinToString(" OR ") { "\"$it\"*" }
                } else {
                    val reserved = setOf("AND", "OR", "NOT", "NEAR")
                    tokens.filter { it.uppercase() !in reserved }.joinToString(" OR ") { "$it*" }
                }
                if (ftsExpr.isNotBlank()) {
                    val archiveClause = if (includeArchived) "" else "AND m.isArchived = 0"
                    val orderBy = if (mode == NexusDatabase.FtsMode.FTS5) {
                        "ORDER BY bm25(memory_fts), m.updatedAt DESC"
                    } else {
                        "ORDER BY m.updatedAt DESC"
                    }
                    val sql = SimpleSQLiteQuery(
                        """
                        SELECT m.* FROM memories m
                        INNER JOIN memory_fts f ON m.id = f.id
                        WHERE memory_fts MATCH ? $archiveClause
                        $orderBy
                        LIMIT 50
                        """.trimIndent(),
                        arrayOf(ftsExpr)
                    )
                    val ftsResult = runCatching { db.memoryDao().searchRaw(sql) }.getOrNull()
                    if (ftsResult != null) return ftsResult
                }
            }
        }
        return if (includeArchived) db.memoryDao().searchFallbackAll(cleaned)
        else db.memoryDao().searchFallback(cleaned)
    }

    // Feedback rules
    fun observeFeedbackRules(): Flow<List<FeedbackRuleEntity>> = db.memoryDao().observeFeedbackRules()
    suspend fun getActiveFeedbackRules(): List<FeedbackRuleEntity> = db.memoryDao().getActiveFeedbackRules()
    suspend fun upsertFeedbackRule(rule: FeedbackRuleEntity) = db.memoryDao().upsertFeedbackRule(rule)
    suspend fun deleteFeedbackRule(id: String) = db.memoryDao().deleteFeedbackRule(id)

    // System prompts
    fun observePrompts(): Flow<List<SystemPromptEntity>> = db.promptDao().observeAll()
    suspend fun getAllPrompts(): List<SystemPromptEntity> = db.promptDao().getAll()
    suspend fun upsertPrompt(prompt: SystemPromptEntity) =
        db.promptDao().upsert(prompt.copy(updatedAt = System.currentTimeMillis()))
    suspend fun deletePrompt(id: String) = db.promptDao().deleteById(id)

    suspend fun buildMergedSystemPrompt(profileId: String, projectId: String): String {
        val prompts = db.promptDao().getAll()
            .filter {
                it.isEnabled && (
                    it.level == "global" ||
                        it.level == "tool" ||
                        (it.level == "project" && (it.projectId.isBlank() || it.projectId == projectId)) ||
                        (it.level == "persona" && it.profileId == profileId) ||
                        it.level == "task"
                    )
            }
            .sortedByDescending { it.priority }

        val rules = db.memoryDao().getActiveFeedbackRules()
        val enabledSkills = db.skillDao().getEnabled().take(4)

        return buildString {
            prompts.forEach { p ->
                appendLine("[${p.level.uppercase()}: ${p.title} v${p.version}]")
                appendLine(p.content.trim())
                appendLine()
            }
            if (rules.isNotEmpty()) {
                appendLine("[FEEDBACK RULES]")
                rules.take(10).forEach { r ->
                    appendLine("- ${r.correctionRule}")
                }
                appendLine()
            }
            if (enabledSkills.isNotEmpty()) {
                appendLine("[ACTIVE SKILLS]")
                enabledSkills.forEach { s ->
                    appendLine("- ${s.name}: ${s.systemInstructions}")
                }
            }
        }.trim()
    }

    // Models
    fun observeModels(): Flow<List<ModelEntity>> = db.modelDao().observeAll()
    suspend fun getAllModels(): List<ModelEntity> = db.modelDao().getAll()
    suspend fun getModelById(id: String): ModelEntity? = db.modelDao().getById(id)
    suspend fun upsertModel(model: ModelEntity) = db.modelDao().upsert(model)
    suspend fun deleteModel(id: String) = db.modelDao().deleteById(id)

    // Research
    fun observeResearchTasks(): Flow<List<ResearchTaskEntity>> = db.researchDao().observeTasks()
    fun observeResearchSources(): Flow<List<ResearchSourceEntity>> = db.researchDao().observeSources()
    suspend fun upsertResearchTask(task: ResearchTaskEntity) =
        db.researchDao().upsertTask(task.copy(updatedAt = System.currentTimeMillis()))
    suspend fun deleteResearchTask(id: String) = db.researchDao().deleteTask(id)
    suspend fun findSourceByUrl(url: String): ResearchSourceEntity? = db.researchDao().findSourceByUrl(url)
    suspend fun upsertResearchSource(source: ResearchSourceEntity) = db.researchDao().upsertSource(source)
    suspend fun deleteResearchSource(id: String) = db.researchDao().deleteSource(id)

    // Worker
    fun observeWorkerTasks(): Flow<List<WorkerTaskEntity>> = db.workerDao().observeTasks()
    fun observeWorkerLogs(taskId: String): Flow<List<WorkerLogEntity>> = db.workerDao().observeLogs(taskId)
    suspend fun getWorkerTask(id: String): WorkerTaskEntity? = db.workerDao().getTask(id)
    suspend fun upsertWorkerTask(task: WorkerTaskEntity) =
        db.workerDao().upsertTask(task.copy(lastActionAt = System.currentTimeMillis()))
    suspend fun deleteWorkerTask(id: String) {
        db.workerDao().deleteLogs(id)
        db.workerDao().deleteCheckpoints(id)
        db.workerDao().deleteTask(id)
    }
    suspend fun logWorker(taskId: String, level: String, message: String) {
        db.workerDao().insertLog(WorkerLogEntity(taskId = taskId, level = level, message = message))
    }
    fun observeWorkerCheckpoints(taskId: String): Flow<List<com.example.data.db.WorkerStepCheckpointEntity>> =
        db.workerDao().observeCheckpoints(taskId)
    suspend fun getWorkerCheckpoints(taskId: String): List<com.example.data.db.WorkerStepCheckpointEntity> =
        db.workerDao().getCheckpoints(taskId)
    suspend fun upsertWorkerCheckpoint(cp: com.example.data.db.WorkerStepCheckpointEntity) =
        db.workerDao().upsertCheckpoint(cp)
    suspend fun recoverInterruptedWorkerTasks(): Int {
        val cpCount = db.workerDao().markStuckRunningCheckpointsInterrupted()
        val taskCount = db.workerDao().markStuckRunningTasksInterrupted()
        return maxOf(cpCount, taskCount)
    }

    // Benchmarks
    fun observeBenchmarks(): Flow<List<com.example.data.db.BenchmarkResultEntity>> =
        db.benchmarkDao().observeAll()
    suspend fun insertBenchmark(result: com.example.data.db.BenchmarkResultEntity) =
        db.benchmarkDao().insert(result)
    suspend fun clearBenchmarks() = db.benchmarkDao().clearAll()

    // Skills
    fun observeSkills(): Flow<List<SkillEntity>> = db.skillDao().observeAll()
    suspend fun upsertSkill(skill: SkillEntity) = db.skillDao().upsert(skill)
    suspend fun deleteSkill(id: String) = db.skillDao().deleteById(id)

    // Documents
    fun observeDocuments(): Flow<List<DocumentRecordEntity>> = db.documentDao().observeAll()
    suspend fun upsertDocument(doc: DocumentRecordEntity) = db.documentDao().upsert(doc)
    suspend fun deleteDocument(id: String) = db.documentDao().deleteById(id)

    // Learning Pipeline (JSONL Dataset for external LoRA / QLoRA)
    fun observeDatasetEntries(): Flow<List<DatasetEntryEntity>> = db.datasetDao().observeAll()
    suspend fun addVerifiedDatasetEntry(
        instruction: String,
        output: String,
        input: String = "",
        correctionNote: String = "",
        source: String = "verified_chat",
        version: String = "v1"
    ): Boolean {
        val hash = sha256Hex("${instruction.trim()}|${input.trim()}|${output.trim()}")
        if (db.datasetDao().countByHash(hash) > 0) return false
        db.datasetDao().upsert(
            DatasetEntryEntity(
                id = "ds_${UUID.randomUUID().toString().take(8)}",
                datasetVersion = version,
                instruction = instruction.trim(),
                input = input.trim(),
                output = output.trim(),
                correctionNote = correctionNote.trim(),
                source = source,
                isVerified = true,
                contentHash = hash
            )
        )
        return true
    }

    suspend fun deleteDatasetEntry(id: String) = db.datasetDao().deleteById(id)

    suspend fun exportDatasetJsonl(): String {
        val entries = db.datasetDao().getVerified()
        return entries.joinToString("\n") { e ->
            val obj = org.json.JSONObject()
            obj.put("instruction", e.instruction)
            obj.put("input", e.input)
            obj.put("output", e.output)
            obj.put("version", e.datasetVersion)
            obj.put("source", e.source)
            if (e.correctionNote.isNotBlank()) obj.put("correction", e.correctionNote)
            obj.toString()
        }
    }

    companion object {
        fun sha256Hex(text: String): String {
            val md = MessageDigest.getInstance("SHA-256")
            return md.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
    }
}
