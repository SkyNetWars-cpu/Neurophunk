package com.example.domain.engine

import android.content.Context
import android.net.Uri
import com.example.data.db.ChatMessageEntity
import com.example.data.db.ChatSessionEntity
import com.example.data.db.ContextSummaryEntity
import com.example.data.db.MemoryEntity
import com.example.data.db.ProjectEntity
import com.example.data.db.ResearchSourceEntity
import com.example.data.db.SkillEntity
import com.example.data.db.SystemPromptEntity
import com.example.data.db.WorkerTaskEntity
import com.example.data.repository.WorkstationRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class BackupPayload(
    val version: Int = 1,
    val exportedAt: Long = System.currentTimeMillis(),
    val projects: List<ProjectEntity> = emptyList(),
    val sessions: List<ChatSessionEntity> = emptyList(),
    val messages: List<ChatMessageEntity> = emptyList(),
    val summaries: List<ContextSummaryEntity> = emptyList(),
    val memories: List<MemoryEntity> = emptyList(),
    val prompts: List<SystemPromptEntity> = emptyList(),
    val skills: List<SkillEntity> = emptyList(),
    val researchSources: List<ResearchSourceEntity> = emptyList(),
    val workerTasks: List<WorkerTaskEntity> = emptyList(),
)

@Serializable
data class BackupManifest(
    val format: String = "nexus_local_backup_v1",
    val payloadSha256: String,
    val counts: Map<String, Int>,
)

/**
 * Exports and imports complete workstation ZIP archives with SHA-256 integrity checks.
 */
class BackupRestoreEngine(
    private val context: Context,
    private val repository: WorkstationRepository,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    suspend fun exportToUri(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val db = repository.db
            val payload = BackupPayload(
                projects = db.projectDao().getAll(),
                sessions = db.chatDao().getAllSessions(),
                messages = db.chatDao().getAllMessages(),
                memories = db.memoryDao().getAll(),
                prompts = db.promptDao().getAll(),
                skills = db.skillDao().getAll(),
                researchSources = db.researchDao().getAllSources(),
                workerTasks = db.workerDao().getAllTasks(),
            )
            val payloadJson = json.encodeToString(BackupPayload.serializer(), payload)
            val sha = WorkstationRepository.sha256Hex(payloadJson)
            val manifest = BackupManifest(
                payloadSha256 = sha,
                counts = mapOf(
                    "projects" to payload.projects.size,
                    "sessions" to payload.sessions.size,
                    "messages" to payload.messages.size,
                    "memories" to payload.memories.size,
                    "prompts" to payload.prompts.size,
                    "skills" to payload.skills.size,
                    "sources" to payload.researchSources.size,
                    "worker_tasks" to payload.workerTasks.size,
                )
            )
            val manifestJson = json.encodeToString(BackupManifest.serializer(), manifest)

            context.contentResolver.openOutputStream(uri)?.use { os ->
                ZipOutputStream(os).use { zos ->
                    zos.putNextEntry(ZipEntry("manifest.json"))
                    zos.write(manifestJson.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()

                    zos.putNextEntry(ZipEntry("payload.json"))
                    zos.write(payloadJson.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            } ?: error("Не удалось записать архив")
            "Экспортировано: ${payload.messages.size} сообщ., ${payload.memories.size} записей памяти. SHA-256: ${sha.take(12)}…"
        }
    }

    suspend fun importFromUri(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            var manifestJson: String? = null
            var payloadJson: String? = null
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val content = readEntry(zis)
                        when (entry.name) {
                            "manifest.json" -> manifestJson = content
                            "payload.json" -> payloadJson = content
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            } ?: error("Не удалось открыть архив")

            val pJson = payloadJson ?: error("В архиве отсутствует payload.json")
            val mJson = manifestJson ?: error("В архиве отсутствует manifest.json")
            val manifest = json.decodeFromString(BackupManifest.serializer(), mJson)
            val actualSha = WorkstationRepository.sha256Hex(pJson)
            if (!actualSha.equals(manifest.payloadSha256, ignoreCase = true)) {
                error("Проверка целостности не пройдена: SHA-256 не совпадает!")
            }

            val payload = json.decodeFromString(BackupPayload.serializer(), pJson)
            val db = repository.db
            payload.projects.forEach { db.projectDao().upsert(it) }
            payload.sessions.forEach { db.chatDao().upsertSession(it) }
            payload.messages.forEach { db.chatDao().insertMessage(it) }
            payload.memories.forEach { db.memoryDao().upsert(it) }
            payload.prompts.forEach { db.promptDao().upsert(it) }
            payload.skills.forEach { db.skillDao().upsert(it) }
            payload.researchSources.forEach { db.researchDao().upsertSource(it) }
            payload.workerTasks.forEach { db.workerDao().upsertTask(it) }

            "Восстановлено (SHA-256 OK): ${payload.sessions.size} чатов, ${payload.messages.size} сообщ., ${payload.memories.size} записей памяти."
        }
    }

    private fun readEntry(zis: ZipInputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var n: Int
        while (zis.read(buf).also { n = it } != -1) {
            out.write(buf, 0, n)
        }
        return out.toString("UTF-8")
    }
}
