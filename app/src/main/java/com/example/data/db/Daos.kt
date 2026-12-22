package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Update
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects")
    suspend fun getAll(): List<ProjectEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(project: ProjectEntity)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_sessions WHERE projectId = :projectId ORDER BY updatedAt DESC")
    fun observeSessions(projectId: String): Flow<List<ChatSessionEntity>>

    @Query("SELECT * FROM chat_sessions ORDER BY updatedAt DESC")
    suspend fun getAllSessions(): List<ChatSessionEntity>

    @Query("SELECT * FROM chat_sessions WHERE id = :sessionId LIMIT 1")
    suspend fun getSession(sessionId: String): ChatSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: ChatSessionEntity)

    @Query("DELETE FROM chat_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: String)

    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId AND isArchived = 0 ORDER BY timestamp ASC")
    fun observeActiveMessages(sessionId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun observeAllMessages(sessionId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId AND isArchived = 0 ORDER BY timestamp ASC")
    suspend fun getActiveMessages(sessionId: String): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE sessionId = :sessionId AND isArchived = 1 ORDER BY timestamp ASC")
    suspend fun getArchivedMessages(sessionId: String): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages ORDER BY timestamp ASC")
    suspend fun getAllMessages(): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE content LIKE '%' || :query || '%' ORDER BY timestamp DESC LIMIT 50")
    suspend fun searchMessages(query: String): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: ChatMessageEntity)

    @Update
    suspend fun updateMessage(message: ChatMessageEntity)

    @Query("UPDATE chat_messages SET isArchived = 1, isCompressed = 1 WHERE id IN (:ids)")
    suspend fun archiveMessages(ids: List<String>)

    @Query("UPDATE chat_messages SET isArchived = 0 WHERE sessionId = :sessionId")
    suspend fun restoreArchivedMessages(sessionId: String)

    @Query("DELETE FROM chat_messages WHERE sessionId = :sessionId")
    suspend fun deleteMessagesForSession(sessionId: String)

    @Query("SELECT * FROM context_summaries WHERE sessionId = :sessionId ORDER BY createdAt DESC")
    fun observeSummaries(sessionId: String): Flow<List<ContextSummaryEntity>>

    @Query("SELECT * FROM context_summaries WHERE sessionId = :sessionId ORDER BY createdAt DESC")
    suspend fun getSummaries(sessionId: String): List<ContextSummaryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSummary(summary: ContextSummaryEntity)

    @Query("DELETE FROM context_summaries WHERE sessionId = :sessionId")
    suspend fun deleteSummariesForSession(sessionId: String)
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories WHERE isArchived = 0 ORDER BY updatedAt DESC")
    fun observeActive(): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories ORDER BY updatedAt DESC")
    suspend fun getAll(): List<MemoryEntity>

    @Query("SELECT * FROM memories WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): MemoryEntity?

    @Query("SELECT * FROM memories WHERE isArchived = 0 AND content LIKE '%' || :query || '%' ORDER BY updatedAt DESC LIMIT 50")
    suspend fun searchFallback(query: String): List<MemoryEntity>

    @Query("SELECT * FROM memories WHERE content LIKE '%' || :query || '%' ORDER BY updatedAt DESC LIMIT 50")
    suspend fun searchFallbackAll(query: String): List<MemoryEntity>

    @RawQuery(observedEntities = [MemoryEntity::class])
    suspend fun searchRaw(query: SupportSQLiteQuery): List<MemoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(memory: MemoryEntity)

    @Query("UPDATE memories SET isArchived = 1, updatedAt = :now WHERE id = :id")
    suspend fun archiveById(id: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE memories SET isArchived = 0, updatedAt = :now WHERE id = :id")
    suspend fun restoreById(id: String, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM memories WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM feedback_rules ORDER BY createdAt DESC")
    fun observeFeedbackRules(): Flow<List<FeedbackRuleEntity>>

    @Query("SELECT * FROM feedback_rules WHERE isActive = 1 ORDER BY createdAt DESC")
    suspend fun getActiveFeedbackRules(): List<FeedbackRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFeedbackRule(rule: FeedbackRuleEntity)

    @Query("DELETE FROM feedback_rules WHERE id = :id")
    suspend fun deleteFeedbackRule(id: String)
}

@Dao
interface PromptDao {
    @Query("SELECT * FROM system_prompts ORDER BY priority DESC, updatedAt DESC")
    fun observeAll(): Flow<List<SystemPromptEntity>>

    @Query("SELECT * FROM system_prompts ORDER BY priority DESC")
    suspend fun getAll(): List<SystemPromptEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(prompt: SystemPromptEntity)

    @Query("DELETE FROM system_prompts WHERE id = :id AND isBuiltIn = 0")
    suspend fun deleteById(id: String)
}

@Dao
interface ModelDao {
    @Query("SELECT * FROM local_models ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM local_models")
    suspend fun getAll(): List<ModelEntity>

    @Query("SELECT * FROM local_models WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(model: ModelEntity)

    @Query("DELETE FROM local_models WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ResearchDao {
    @Query("SELECT * FROM research_tasks ORDER BY updatedAt DESC")
    fun observeTasks(): Flow<List<ResearchTaskEntity>>

    @Query("SELECT * FROM research_tasks WHERE id = :id LIMIT 1")
    suspend fun getTask(id: String): ResearchTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: ResearchTaskEntity)

    @Query("DELETE FROM research_tasks WHERE id = :id")
    suspend fun deleteTask(id: String)

    @Query("SELECT * FROM research_sources ORDER BY fetchedAt DESC")
    fun observeSources(): Flow<List<ResearchSourceEntity>>

    @Query("SELECT * FROM research_sources ORDER BY fetchedAt DESC")
    suspend fun getAllSources(): List<ResearchSourceEntity>

    @Query("SELECT * FROM research_sources WHERE canonicalUrl = :url LIMIT 1")
    suspend fun findSourceByUrl(url: String): ResearchSourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSource(source: ResearchSourceEntity)

    @Query("DELETE FROM research_sources WHERE id = :id")
    suspend fun deleteSource(id: String)
}

@Dao
interface WorkerDao {
    @Query("SELECT * FROM worker_tasks ORDER BY lastActionAt DESC")
    fun observeTasks(): Flow<List<WorkerTaskEntity>>

    @Query("SELECT * FROM worker_tasks WHERE id = :id LIMIT 1")
    suspend fun getTask(id: String): WorkerTaskEntity?

    @Query("SELECT * FROM worker_tasks")
    suspend fun getAllTasks(): List<WorkerTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: WorkerTaskEntity)

    @Query("DELETE FROM worker_tasks WHERE id = :id")
    suspend fun deleteTask(id: String)

    @Query("SELECT * FROM worker_logs WHERE taskId = :taskId ORDER BY timestamp DESC LIMIT 200")
    fun observeLogs(taskId: String): Flow<List<WorkerLogEntity>>

    @Insert
    suspend fun insertLog(log: WorkerLogEntity)

    @Query("DELETE FROM worker_logs WHERE taskId = :taskId")
    suspend fun deleteLogs(taskId: String)

    @Query("SELECT * FROM worker_step_checkpoints WHERE taskId = :taskId ORDER BY stepIndex ASC")
    fun observeCheckpoints(taskId: String): Flow<List<WorkerStepCheckpointEntity>>

    @Query("SELECT * FROM worker_step_checkpoints WHERE taskId = :taskId ORDER BY stepIndex ASC")
    suspend fun getCheckpoints(taskId: String): List<WorkerStepCheckpointEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCheckpoint(checkpoint: WorkerStepCheckpointEntity)

    @Query("DELETE FROM worker_step_checkpoints WHERE taskId = :taskId")
    suspend fun deleteCheckpoints(taskId: String)

    @Query("UPDATE worker_step_checkpoints SET status = 'Interrupted', errorReason = 'Процесс был прерван до завершения этапа', updatedAt = :now WHERE status = 'Running'")
    suspend fun markStuckRunningCheckpointsInterrupted(now: Long = System.currentTimeMillis()): Int

    @Query("UPDATE worker_tasks SET status = 'interrupted', lastActionAt = :now WHERE status = 'running'")
    suspend fun markStuckRunningTasksInterrupted(now: Long = System.currentTimeMillis()): Int
}

@Dao
interface BenchmarkDao {
    @Query("SELECT * FROM benchmark_results ORDER BY createdAt DESC LIMIT 50")
    fun observeAll(): Flow<List<BenchmarkResultEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(result: BenchmarkResultEntity)

    @Query("DELETE FROM benchmark_results WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM benchmark_results")
    suspend fun clearAll()
}

@Dao
interface SkillDao {
    @Query("SELECT * FROM skills ORDER BY isBuiltIn DESC, name ASC")
    fun observeAll(): Flow<List<SkillEntity>>

    @Query("SELECT * FROM skills WHERE isEnabled = 1")
    suspend fun getEnabled(): List<SkillEntity>

    @Query("SELECT * FROM skills")
    suspend fun getAll(): List<SkillEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(skill: SkillEntity)

    @Query("DELETE FROM skills WHERE id = :id AND isBuiltIn = 0")
    suspend fun deleteById(id: String)
}

@Dao
interface DocumentDao {
    @Query("SELECT * FROM documents ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DocumentRecordEntity>>

    @Query("SELECT * FROM documents")
    suspend fun getAll(): List<DocumentRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(doc: DocumentRecordEntity)

    @Query("DELETE FROM documents WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface DatasetDao {
    @Query("SELECT * FROM dataset_entries ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DatasetEntryEntity>>

    @Query("SELECT * FROM dataset_entries WHERE isVerified = 1 ORDER BY createdAt ASC")
    suspend fun getVerified(): List<DatasetEntryEntity>

    @Query("SELECT COUNT(*) FROM dataset_entries WHERE contentHash = :hash")
    suspend fun countByHash(hash: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: DatasetEntryEntity)

    @Query("DELETE FROM dataset_entries WHERE id = :id")
    suspend fun deleteById(id: String)
}
