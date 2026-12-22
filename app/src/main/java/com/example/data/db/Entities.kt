package com.example.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(
    tableName = "chat_sessions",
    indices = [Index("projectId"), Index("updatedAt")]
)
data class ChatSessionEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val title: String,
    val profileId: String = "profile_general",
    val modelId: String = "",
    val isCompanionMode: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(
    tableName = "chat_messages",
    indices = [Index("sessionId"), Index("timestamp"), Index("isArchived")]
)
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val role: String, // "user", "assistant", "system", "tool"
    val speakerName: String = "",
    val content: String,
    val estimatedTokens: Int = 0,
    val isArchived: Boolean = false,
    val isCompressed: Boolean = false,
    val sourceRefs: String = "",
    val modelLabel: String = "",
    val tokensPerSecond: Float = 0f,
    val timestamp: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(
    tableName = "context_summaries",
    indices = [Index("sessionId")]
)
data class ContextSummaryEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val goal: String,
    val completedActions: String,
    val decisions: String,
    val keyFacts: String,
    val errors: String,
    val openTasks: String,
    val nextStep: String,
    val sourceMessageIds: String, // comma-separated IDs so originals remain linked
    val compressedMessageCount: Int,
    val estimatedTokens: Int,
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * Memory categories:
 * working | long_term | episodic | project | error | technical
 * Statuses:
 * verified | hypothesis | rejected | outdated | pending_review
 */
@Serializable
@Entity(
    tableName = "memories",
    indices = [Index("category"), Index("status"), Index("projectId"), Index("isArchived")]
)
data class MemoryEntity(
    @PrimaryKey val id: String,
    val content: String,
    val category: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val source: String = "manual",
    val projectId: String = "default_project",
    val confidence: Float = 0.8f,
    val status: String = "pending_review",
    val evidenceRefs: String = "",
    val isArchived: Boolean = false,
)

@Serializable
@Entity(
    tableName = "feedback_rules",
    indices = [Index("isActive")]
)
data class FeedbackRuleEntity(
    @PrimaryKey val id: String,
    val triggerPattern: String,
    val correctionRule: String,
    val originalMistake: String,
    val testExample: String,
    val relatedMemoryIds: String = "",
    val contradictionNote: String = "",
    val isActive: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * Prompt levels: global | project | persona | task | tool
 */
@Serializable
@Entity(
    tableName = "system_prompts",
    indices = [Index("level"), Index("profileId"), Index("priority")]
)
data class SystemPromptEntity(
    @PrimaryKey val id: String,
    val title: String,
    val level: String,
    val profileId: String = "",
    val projectId: String = "",
    val content: String,
    val version: Int = 1,
    val priority: Int = 50,
    val isEnabled: Boolean = true,
    val isBuiltIn: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "local_models")
data class ModelEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val fileName: String,
    val localPath: String,
    val repoId: String = "",
    val downloadUrl: String = "",
    val fileSizeBytes: Long = 0L,
    val expectedSha256: String = "",
    val actualSha256: String = "",
    val shaVerified: Boolean = false,
    val architecture: String = "",
    val ggufVersion: Int = 0,
    val tensorCount: Long = 0L,
    val trainedContextLength: Int = 0,
    val quantization: String = "",
    val isCompatible: Boolean = false,
    val compatibilityNote: String = "",
    // Per-model generation params
    val threads: Int = 4,
    val contextLength: Int = 2048,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val repeatPenalty: Float = 1.1f,
    val batchSize: Int = 512,
    val lastTokensPerSec: Float = 0f,
    val isInstalled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(
    tableName = "research_tasks",
    indices = [Index("projectId"), Index("status")]
)
data class ResearchTaskEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val query: String,
    val mode: String, // "standard" | "silent"
    val status: String, // "queued" | "running" | "paused" | "completed" | "failed" | "cancelled"
    val maxPages: Int = 5,
    val maxDepth: Int = 1,
    val pagesProcessed: Int = 0,
    val errorsCount: Int = 0,
    val domainFilter: String = "",
    val summary: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(
    tableName = "research_sources",
    indices = [Index("taskId"), Index("canonicalUrl", unique = true)]
)
data class ResearchSourceEntity(
    @PrimaryKey val id: String,
    val taskId: String = "",
    val projectId: String = "default_project",
    val canonicalUrl: String,
    val title: String,
    val excerpt: String,
    val fullText: String,
    val codeBlocksJson: String = "[]",
    val tablesJson: String = "[]",
    val linksCount: Int = 0,
    val contentType: String = "text/html",
    val contentHashSha256: String = "",
    val fetchedAt: Long = System.currentTimeMillis(),
)

/**
 * Worker statuses:
 * queued | planning | running | waiting_for_user | paused | failed | completed | cancelled
 */
@Serializable
@Entity(
    tableName = "worker_tasks",
    indices = [Index("projectId"), Index("status")]
)
data class WorkerTaskEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val title: String,
    val description: String,
    val planJson: String = "[]", // List<String> serialized
    val status: String = "queued",
    val currentStepIndex: Int = 0,
    val totalSteps: Int = 0,
    val attempts: Int = 0,
    val maxAttempts: Int = 3,
    val requiresUserConfirmation: Boolean = false,
    val pendingActionDescription: String = "",
    val resultSummary: String = "",
    val nextStep: String = "",
    val lastActionAt: Long = System.currentTimeMillis(),
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(
    tableName = "worker_logs",
    indices = [Index("taskId"), Index("timestamp")]
)
data class WorkerLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val taskId: String,
    val level: String = "INFO", // INFO | WARN | ERROR | TOOL
    val message: String,
    val timestamp: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "skills")
data class SkillEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val systemInstructions: String,
    val toolsCsv: String = "",
    val examples: String = "",
    val constraints: String = "",
    val version: String = "1.0.0",
    val dependencies: String = "",
    val isEnabled: Boolean = true,
    val isBuiltIn: Boolean = false,
)

@Serializable
@Entity(
    tableName = "documents",
    indices = [Index("projectId")]
)
data class DocumentRecordEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val fileName: String,
    val extension: String,
    val sizeBytes: Long,
    val sha256: String,
    val uriString: String,
    val summary: String = "",
    val extractedPreview: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "dataset_entries")
data class DatasetEntryEntity(
    @PrimaryKey val id: String,
    val datasetVersion: String = "v1",
    val instruction: String,
    val input: String = "",
    val output: String,
    val correctionNote: String = "",
    val source: String = "verified_chat",
    val isVerified: Boolean = true,
    val contentHash: String,
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * Per-step checkpoint persisted BEFORE and AFTER every Worker action
 * so killed processes resume safely without repeating irreversible operations.
 * Status: Pending | Running | Completed | Failed | Interrupted
 */
@Serializable
@Entity(
    tableName = "worker_step_checkpoints",
    indices = [Index("taskId"), Index("status")]
)
data class WorkerStepCheckpointEntity(
    @PrimaryKey val id: String,
    val taskId: String,
    val stepIndex: Int,
    val title: String,
    val toolName: String = "auto",
    val dependsOnIndex: Int = -1,
    val successCriteria: String = "",
    val inputData: String = "",
    val outputData: String = "",
    val verifiedFacts: String = "",
    val assumptions: String = "",
    val status: String = "Pending",
    val isIrreversible: Boolean = false,
    val attempts: Int = 0,
    val errorReason: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * Persisted local inference benchmark measurements (TTFT, tok/s, load/unload, threads).
 */
@Serializable
@Entity(
    tableName = "benchmark_results",
    indices = [Index("modelId"), Index("createdAt")]
)
data class BenchmarkResultEntity(
    @PrimaryKey val id: String,
    val modelId: String,
    val modelName: String,
    val threads: Int,
    val contextLength: Int,
    val loadTimeMs: Long = 0L,
    val unloadTimeMs: Long = 0L,
    val ttftMs: Long = 0L,
    val totalTimeMs: Long = 0L,
    val tokensGenerated: Int = 0,
    val tokensPerSecond: Float = 0f,
    val promptPreview: String = "",
    val errorMessage: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)
