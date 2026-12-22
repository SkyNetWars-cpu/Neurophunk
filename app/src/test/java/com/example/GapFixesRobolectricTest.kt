package com.example

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.example.core.MemoryEstimator
import com.example.core.NetworkSecurityHelper
import com.example.core.PerformanceProfile
import com.example.data.db.BenchmarkResultEntity
import com.example.data.db.ChatMessageEntity
import com.example.data.db.ContextSummaryEntity
import com.example.data.db.NexusDatabase
import com.example.data.db.WorkerStepCheckpointEntity
import com.example.data.db.WorkerTaskEntity
import com.example.data.repository.WorkstationRepository
import com.example.domain.engine.ContextEngine
import com.example.domain.engine.PlannedStep
import com.example.domain.engine.StepExecutionResult
import com.example.domain.engine.StepVerifier
import com.example.domain.engine.WebResearchEngine
import com.example.domain.engine.WorkerEngine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GapFixesRobolectricTest {

    @Test
    fun `memory estimator includes kv cache buffers overhead and blocks unsafe oom loads`() {
        val sixGb = 6L * 1024L * 1024L * 1024L
        val freeRam = 3200L * 1024L * 1024L

        val safe = MemoryEstimator.estimate(
            fileSizeBytes = 1000L * 1024L * 1024L,
            contextLength = 2048,
            batchSize = 256,
            architecture = "qwen2",
            availableRamBytes = freeRam,
            totalRamBytes = sixGb,
        )
        assertTrue(safe.totalRequiredMb > safe.weightsMb + 200L)
        assertTrue(safe.kvCacheMb >= 32L)
        assertTrue(safe.computeBuffersMb > 0L)
        assertTrue(safe.nativeOverheadMb > 0L)
        assertTrue(safe.androidReserveMb >= 900L)
        assertEquals("SAFE", safe.riskLevel)
        assertTrue(safe.isSafeToLoad)

        val blocked = MemoryEstimator.estimate(
            fileSizeBytes = 4900L * 1024L * 1024L,
            contextLength = 4096,
            batchSize = 512,
            architecture = "llama",
            availableRamBytes = freeRam,
            totalRamBytes = sixGb,
        )
        assertEquals("BLOCK", blocked.riskLevel)
        assertFalse(blocked.isSafeToLoad)

        // Larger context increases KV cache estimate
        val smallCtx = MemoryEstimator.estimate(1500L * 1024L * 1024L, 1024, 256, "llama", freeRam, sixGb)
        val largeCtx = MemoryEstimator.estimate(1500L * 1024L * 1024L, 4096, 256, "llama", freeRam, sixGb)
        assertTrue(largeCtx.kvCacheMb > smallCtx.kvCacheMb)

        assertTrue(PerformanceProfile.ECO.recommendedThreads < PerformanceProfile.BALANCED.recommendedThreads)
        assertTrue(PerformanceProfile.BALANCED.recommendedThreads < PerformanceProfile.PERFORMANCE.recommendedThreads)
    }

    @Test
    fun `network security helper blocks unsafe research urls allows lan llm http and redacts secrets`() {
        // Web research must reject private, loopback, metadata, and non-http(s) URLs
        assertTrue(NetworkSecurityHelper.validatePublicResearchUrl("http://127.0.0.1:8080/api", resolveDns = false).isFailure)
        assertTrue(NetworkSecurityHelper.validatePublicResearchUrl("http://localhost:8000", resolveDns = false).isFailure)
        assertTrue(NetworkSecurityHelper.validatePublicResearchUrl("http://169.254.169.254/latest/meta-data", resolveDns = false).isFailure)
        assertTrue(NetworkSecurityHelper.validatePublicResearchUrl("http://192.168.1.5/admin", resolveDns = false).isFailure)
        assertTrue(NetworkSecurityHelper.validatePublicResearchUrl("file:///etc/passwd", resolveDns = false).isFailure)
        assertTrue(NetworkSecurityHelper.validatePublicResearchUrl("https://kotlinlang.org/docs/home.html", resolveDns = false).isSuccess)

        // External LLM server allows HTTPS globally and HTTP only on loopback/LAN
        assertTrue(NetworkSecurityHelper.validateLlmServerUrl("http://127.0.0.1:8080").isSuccess)
        assertTrue(NetworkSecurityHelper.validateLlmServerUrl("http://192.168.1.42:11434").isSuccess)
        assertTrue(NetworkSecurityHelper.validateLlmServerUrl("https://llm.example.com").isSuccess)
        assertTrue(NetworkSecurityHelper.validateLlmServerUrl("http://public-llm.example.com:8080").isFailure)

        // Secret redaction scrubs bearer tokens and api keys
        val leaked = "Authorization: Bearer sk-abc123XYZ api_key=mySecretKey42 token=tok_999"
        val clean = NetworkSecurityHelper.redactSecrets(leaked)
        assertFalse(clean.contains("sk-abc123XYZ"))
        assertFalse(clean.contains("mySecretKey42"))
        assertFalse(clean.contains("tok_999"))
        assertTrue(clean.contains("[REDACTED]"))
    }

    @Test
    fun `context engine validates llm json rejects stubs merges prior summaries and recalls archive`() = runTest {
        val prev = ContextSummaryEntity(
            id = "sum_prev",
            sessionId = "s1",
            goal = "Миграция базы Room v1->v2",
            completedActions = "Создан план",
            decisions = "Не использовать fallbackToDestructiveMigration",
            keyFacts = "Путь: NexusDatabase.kt",
            errors = "Ошибка OOM на 4096 ctx",
            openTasks = "Добавить тесты",
            nextStep = "Написать миграцию",
            sourceMessageIds = "m0",
            compressedMessageCount = 2,
            estimatedTokens = 50,
        )
        val toArchive = listOf(
            ChatMessageEntity(id = "m1", sessionId = "s1", role = "user", content = "Нужно сохранить SHA-256"),
            ChatMessageEntity(id = "m2", sessionId = "s1", role = "assistant", content = "Добавили колонку checkpoint"),
        )

        // Invalid/stub JSON must be rejected
        assertNull(ContextEngine.parseAndValidateLlmSummary("""{"goal":""}""", "s1", prev, toArchive))
        assertNull(ContextEngine.parseAndValidateLlmSummary("не json", "s1", prev, toArchive))

        // Valid JSON merges previous facts, decisions, errors & source IDs without dropping them
        val validJson = """
            Вот резюме:
            {"goal":"Завершить миграцию Room v1->v2","completedActions":"Добавлены таблицы","decisions":"Оставлен FTS5","keyFacts":"Таблица benchmark_results","errors":"","openTasks":"Проверить на S20 FE","nextStep":"Запустить тесты"}
        """.trimIndent()
        val parsed = ContextEngine.parseAndValidateLlmSummary(validJson, "s1", prev, toArchive)
        assertNotNull(parsed)
        assertTrue(parsed!!.decisions.contains("fallbackToDestructiveMigration"))
        assertTrue(parsed.decisions.contains("FTS5"))
        assertTrue(parsed.keyFacts.contains("NexusDatabase.kt"))
        assertTrue(parsed.keyFacts.contains("benchmark_results"))
        assertTrue(parsed.errors.contains("OOM"))
        assertTrue(parsed.sourceMessageIds.contains("m0"))
        assertTrue(parsed.sourceMessageIds.contains("m1"))
        assertEquals(4, parsed.compressedMessageCount)

        // Archive recall returns matching messages
        val recalled = ContextEngine.recallFromArchive(toArchive, "SHA-256", limit = 3)
        assertEquals(1, recalled.size)
        assertEquals("m1", recalled.first().id)

        // compressWithOptionalLlm falls back gracefully if LLM returns garbage
        val active = (1..8).map { ChatMessageEntity(id = "a$it", sessionId = "s1", role = if (it % 2 == 1) "user" else "assistant", content = "Факт $it про GGUF") }
        val fallback = ContextEngine.compressWithOptionalLlm("s1", active, prev, keepRecentCount = 4) {
            Result.success("битый ответ без json")
        }
        assertNotNull(fallback)
        assertTrue(fallback!!.first.keyFacts.contains("NexusDatabase.kt"))
        assertEquals(4, fallback.second.size)
    }

    @Test
    fun `worker engine validates plans recovers stuck tasks skips completed irreversible ops and verifies outputs`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val db = NexusDatabase.create(context, inMemory = true)
        val repo = WorkstationRepository(db)
        val worker = WorkerEngine(repo, WebResearchEngine(repo))

        // StepVerifier refuses empty or unexecuted outputs
        val step = PlannedStep(title = "Анализ", tool = "llm_analyze", successCriteria = "Есть вывод")
        val emptyCheck = StepVerifier.verify(step, StepExecutionResult(toolExecuted = true, output = "   "), "Сделать анализ системы")
        assertFalse(emptyCheck.isVerified)
        val unexecutedCheck = StepVerifier.verify(step, StepExecutionResult(toolExecuted = false, output = "fake"), "Сделать анализ системы")
        assertFalse(unexecutedCheck.isVerified)
        val validCheck = StepVerifier.verify(
            PlannedStep(title = "Поиск", tool = "memory_search"),
            StepExecutionResult(toolExecuted = true, output = "Найдено записей: 2", verifiedFacts = listOf("Факт 1")),
            "Поиск",
        )
        assertTrue(validCheck.isVerified)
        assertEquals(listOf("Факт 1"), validCheck.verifiedFacts)

        // Structured LLM JSON plan parsing
        val parsedPlan = worker.parseStructuredLlmPlanJson(
            """[{"title":"Маршрут","tool":"route","dependsOnIndex":-1},{"title":"Поиск","tool":"memory_search","dependsOnIndex":0},{"title":"Хак","tool":"shell_exec","dependsOnIndex":1}]"""
        )
        assertEquals(2, parsedPlan.size) // unknown tool shell_exec rejected!

        // Recovery marks stuck Running tasks & checkpoints as Interrupted
        val taskId = "wrk_test_rec"
        val plan = listOf(
            PlannedStep("Этап 1 (уже записано)", tool = "memory_save", dependsOnIndex = -1, isIrreversible = true),
            PlannedStep("Этап 2 (застрял)", tool = "route", dependsOnIndex = 0, isIrreversible = false),
        )
        repo.upsertWorkerTask(
            WorkerTaskEntity(
                id = taskId,
                projectId = "default_project",
                title = "Recovery test",
                description = "Проверка восстановления после смерти процесса",
                planJson = worker.encodeStructuredPlan(plan),
                status = "running",
                totalSteps = 2,
            )
        )
        repo.upsertWorkerCheckpoint(
            WorkerStepCheckpointEntity(
                id = "${taskId}_cp_0",
                taskId = taskId,
                stepIndex = 0,
                title = plan[0].title,
                toolName = "memory_save",
                status = "Completed",
                outputData = "saved_once",
                verifiedFacts = "Запись уже создана",
                isIrreversible = true,
            )
        )
        repo.upsertWorkerCheckpoint(
            WorkerStepCheckpointEntity(
                id = "${taskId}_cp_1",
                taskId = taskId,
                stepIndex = 1,
                title = plan[1].title,
                toolName = "route",
                status = "Running",
                isIrreversible = false,
            )
        )

        val recovered = worker.recoverInterruptedTasks()
        assertTrue(recovered >= 1)
        assertEquals("interrupted", repo.getWorkerTask(taskId)?.status)
        val cpsAfterRecover = repo.getWorkerCheckpoints(taskId)
        assertEquals("Completed", cpsAfterRecover[0].status)
        assertEquals("Interrupted", cpsAfterRecover[1].status)

        // Resuming MUST skip Completed irreversible step 0 and NOT duplicate memory_save!
        val beforeMemories = repo.getAllMemories().count { it.source == "worker:$taskId" }
        worker.runTask(repo.getWorkerTask(taskId)!!)
        val afterMemories = repo.getAllMemories().count { it.source == "worker:$taskId" }
        assertEquals(beforeMemories, afterMemories)
        assertEquals("completed", repo.getWorkerTask(taskId)?.status)

        db.close()
    }

    @Test
    fun `room migration 1 to 2 creates checkpoint and benchmark tables without dropping data`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val factory = FrameworkSQLiteOpenHelperFactory()
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS projects (id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, description TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
                    db.execSQL("INSERT INTO projects VALUES ('p1','Legacy','desc',1,1)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        val helper = factory.create(config)
        val db = helper.writableDatabase
        NexusDatabase.MIGRATION_1_2.migrate(db)

        // Existing data preserved
        db.query("SELECT name FROM projects WHERE id = 'p1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Legacy", c.getString(0))
        }
        // New tables usable
        db.execSQL("INSERT INTO worker_step_checkpoints (id,taskId,stepIndex,title,toolName,dependsOnIndex,successCriteria,inputData,outputData,verifiedFacts,assumptions,status,isIrreversible,attempts,errorReason,updatedAt) VALUES ('c1','t1',0,'Step','route',-1,'','','','','','Pending',0,0,'',1)")
        db.execSQL("INSERT INTO benchmark_results (id,modelId,modelName,threads,contextLength,loadTimeMs,unloadTimeMs,ttftMs,totalTimeMs,tokensGenerated,tokensPerSecond,promptPreview,errorMessage,createdAt) VALUES ('b1','m1','Qwen',4,2048,500,50,120,1000,20,20.0,'hi','',1)")
        db.query("SELECT COUNT(*) FROM worker_step_checkpoints").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }
        db.query("SELECT COUNT(*) FROM benchmark_results").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1, c.getInt(0))
        }
        helper.close()
    }

    @Test
    fun `benchmark dao persists and clears thread comparisons`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val db = NexusDatabase.create(context, inMemory = true)
        val repo = WorkstationRepository(db)

        listOf(4, 6, 8).forEach { t ->
            repo.insertBenchmark(
                BenchmarkResultEntity(
                    id = "bm_$t",
                    modelId = "mdl_1",
                    modelName = "Qwen-1.5B",
                    threads = t,
                    contextLength = 2048,
                    loadTimeMs = 450L,
                    unloadTimeMs = 40L,
                    ttftMs = 180L,
                    totalTimeMs = 2000L,
                    tokensGenerated = 30,
                    tokensPerSecond = t * 2.1f,
                )
            )
        }
        val saved = repo.observeBenchmarks().first()
        assertEquals(3, saved.size)
        repo.clearBenchmarks()
        assertTrue(repo.observeBenchmarks().first().isEmpty())
        db.close()
    }

    @Test
    fun `prompt budget trims oversized russian prompt and unloaded local mode returns clean error`() = runTest {
        assertEquals(512, com.example.data.db.ModelEntity(id = "m", displayName = "M", fileName = "m.gguf", localPath = "/tmp/m.gguf").batchSize)
        assertEquals(512, PerformanceProfile.BALANCED.recommendedBatchSize)

        val hugeSystem = (1..120).joinToString("\n") { "Правило $it: проверяй байты и заголовки GGUF в локальной памяти Android." }
        val longHistory = (1..20).map { i ->
            com.example.domain.engine.ChatTurn(
                role = if (i % 2 == 1) "user" else "assistant",
                content = "Сообщение #$i: подробный анализ архитектуры модели и структуры кэша для Snapdragon 865."
            )
        } + com.example.domain.engine.ChatTurn(role = "user", content = "Последний вопрос пользователя")

        val fitted = com.example.domain.engine.PromptBudget.fitToContext(
            systemPrompt = hugeSystem,
            history = longHistory,
            contextSize = 1024,
            requestedMaxTokens = 640,
        )
        assertTrue(fitted.wasTrimmed)
        assertTrue(fitted.maxPredictTokens <= 512)
        assertEquals("Последний вопрос пользователя", fitted.history.last().content)

        val chatMl = com.example.domain.engine.PromptBudget.formatChatMlFallback("Система", fitted.history.takeLast(1))
        assertTrue(chatMl.contains("<|im_start|>system"))
        assertTrue(chatMl.contains("<|im_start|>user"))
        assertTrue(chatMl.endsWith("<|im_start|>assistant\n"))

        val fullFittedChatMl = com.example.domain.engine.PromptBudget.formatChatMlFallback(fitted.systemPrompt, fitted.history)
        val totalPromptTokens = ContextEngine.estimateTokens(fullFittedChatMl)
        assertTrue("Expected prompt <= 1024 - maxPredict, got $totalPromptTokens (maxPredict=${fitted.maxPredictTokens})",
            totalPromptTokens < 1024 - fitted.maxPredictTokens)

        val mgr = com.example.domain.engine.InferenceManager()
        val events = mutableListOf<com.example.domain.engine.InferenceStreamEvent>()
        mgr.generateStream(
            backendMode = com.example.core.InferenceBackendMode.LOCAL_GGUF,
            systemPrompt = "Тест",
            history = listOf(com.example.domain.engine.ChatTurn("user", "Привет")),
            externalUrl = "",
            externalModel = "",
            externalApiKey = "",
        ).collect { events.add(it) }
        assertTrue(events.single() is com.example.domain.engine.InferenceStreamEvent.Error)
    }
}
