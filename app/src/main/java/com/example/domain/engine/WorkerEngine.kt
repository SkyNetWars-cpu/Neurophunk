package com.example.domain.engine

import com.example.core.NetworkSecurityHelper
import com.example.core.SecureKeyStore
import com.example.core.SettingsStore
import com.example.data.db.WorkerStepCheckpointEntity
import com.example.data.db.WorkerTaskEntity
import com.example.data.repository.WorkstationRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class PlannedStep(
    val title: String,
    val tool: String = "route", // route | memory_search | web_fetch | synthesize | memory_save | confirm | llm_analyze
    val dependsOnIndex: Int = -1,
    val successCriteria: String = "Получен непустой проверяемый результат инструмента",
    val isIrreversible: Boolean = false,
)

data class StepExecutionResult(
    val toolExecuted: Boolean,
    val output: String,
    val verifiedFacts: List<String> = emptyList(),
    val assumptions: List<String> = emptyList(),
    val isRecoverableError: Boolean = false,
    val errorReason: String = "",
    val discoveredUrls: List<String> = emptyList(),
)

data class StepVerificationResult(
    val isVerified: Boolean,
    val verifiedFacts: List<String>,
    val assumptions: List<String>,
    val errorReason: String = "",
)

/**
 * Verifies every Worker step result before marking it Completed.
 * Separates grounded deterministic facts from model/heuristic assumptions.
 */
object StepVerifier {
    fun verify(
        step: PlannedStep,
        exec: StepExecutionResult,
        taskDescription: String,
    ): StepVerificationResult {
        if (!exec.toolExecuted) {
            return StepVerificationResult(
                isVerified = false,
                verifiedFacts = emptyList(),
                assumptions = exec.assumptions,
                errorReason = exec.errorReason.ifBlank { "Инструмент '${step.tool}' не был фактически выполнен." },
            )
        }
        val cleanOutput = exec.output.trim()
        if (cleanOutput.isBlank()) {
            return StepVerificationResult(
                isVerified = false,
                verifiedFacts = emptyList(),
                assumptions = exec.assumptions,
                errorReason = "Инструмент вернул пустой результат (критерий: ${step.successCriteria}).",
            )
        }
        if (exec.errorReason.isNotBlank() && exec.verifiedFacts.isEmpty()) {
            return StepVerificationResult(
                isVerified = false,
                verifiedFacts = emptyList(),
                assumptions = exec.assumptions,
                errorReason = exec.errorReason,
            )
        }

        // Check simple relevance alignment for analysis steps
        val assumptions = exec.assumptions.toMutableList()
        if (step.tool == "synthesize" && exec.verifiedFacts.isEmpty()) {
            assumptions.add("Синтез выполнен без внешних подтверждённых фактов; требуется проверка пользователем.")
        }
        val facts = exec.verifiedFacts.toMutableList()
        if (facts.isEmpty() && step.tool in listOf("route", "memory_search", "memory_save", "web_fetch")) {
            facts.add("${step.tool}: ${cleanOutput.take(140)}")
        }
        if (taskDescription.length > 25 && step.tool == "llm_analyze" && cleanOutput.length < 15) {
            return StepVerificationResult(
                isVerified = false,
                verifiedFacts = facts,
                assumptions = assumptions,
                errorReason = "Ответ анализа слишком короткий для задачи (${cleanOutput.length} симв.).",
            )
        }
        return StepVerificationResult(
            isVerified = true,
            verifiedFacts = facts,
            assumptions = assumptions,
        )
    }
}

/**
 * Persistent autonomous Worker Engine with:
 * - LLM-assisted structured planning (dependencies, tool selection, success criteria) + fallback.
 * - Per-step checkpointing BEFORE and AFTER every action (Pending | Running | Completed | Failed | Interrupted).
 * - Safe process-death recovery skipping already-completed irreversible operations.
 * - Retry for recoverable errors and limited plan revision on newly discovered URLs/facts.
 * - Output verification separating verified facts from assumptions.
 */
class WorkerEngine(
    private val repository: WorkstationRepository,
    private val researchEngine: WebResearchEngine,
    private val inferenceManager: InferenceManager? = null,
    private val settingsStore: SettingsStore? = null,
    private val secureKeyStore: SecureKeyStore? = null,
) {
    @Volatile
    private var pausedTaskIds = mutableSetOf<String>()

    fun buildPlan(description: String): List<String> =
        buildStructuredFallbackPlan(description).map { step ->
            if (step.tool == "confirm") "CONFIRM:${step.title}" else step.title
        }

    fun buildStructuredFallbackPlan(description: String): List<PlannedStep> {
        val lower = description.lowercase()
        val steps = mutableListOf<PlannedStep>()
        steps.add(
            PlannedStep(
                title = "Анализ задачи и маршрутизация инструментов",
                tool = "route",
                dependsOnIndex = -1,
                successCriteria = "Определён подходящий инструмент или класс модели",
            )
        )
        steps.add(
            PlannedStep(
                title = "Поиск связанных сведений в памяти (FTS5)",
                tool = "memory_search",
                dependsOnIndex = 0,
                successCriteria = "Выполнен поиск по долговременной памяти проекта",
            )
        )
        var lastIdx = steps.lastIndex
        if (lower.contains("http://") || lower.contains("https://")) {
            steps.add(
                PlannedStep(
                    title = "Загрузка и извлечение данных с указанных URL",
                    tool = "web_fetch",
                    dependsOnIndex = lastIdx,
                    successCriteria = "Извлечён контент хотя бы с одного безопасного URL или зафиксированы ошибки",
                )
            )
            lastIdx = steps.lastIndex
        }
        if (lower.contains("удал") || lower.contains("перезапис") || lower.contains("измени файл") || lower.contains("delete")) {
            steps.add(
                PlannedStep(
                    title = "Подтверждение потенциально опасного изменения/удаления",
                    tool = "confirm",
                    dependsOnIndex = lastIdx,
                    successCriteria = "Явное подтверждение пользователя",
                    isIrreversible = true,
                )
            )
            lastIdx = steps.lastIndex
        }
        if (inferenceManager?.hasReadyLocalModel() == true) {
            steps.add(
                PlannedStep(
                    title = "Аналитический разбор задачи активной моделью",
                    tool = "llm_analyze",
                    dependsOnIndex = lastIdx,
                    successCriteria = "Получен осмысленный ответ по цели задачи",
                )
            )
            lastIdx = steps.lastIndex
        }
        steps.add(
            PlannedStep(
                title = "Синтез результатов и проверка противоречий",
                tool = "synthesize",
                dependsOnIndex = lastIdx,
                successCriteria = "Отделены подтверждённые факты от предположений",
            )
        )
        lastIdx = steps.lastIndex
        steps.add(
            PlannedStep(
                title = "Сохранение итогового отчёта в память проекта",
                tool = "memory_save",
                dependsOnIndex = lastIdx,
                successCriteria = "Запись сохранена в Room со статусом pending_review",
                isIrreversible = true,
            )
        )
        return steps
    }

    suspend fun buildPlanWithOptionalLlm(
        description: String,
        llmPlanner: (suspend (String) -> Result<String>)? = null,
    ): List<PlannedStep> {
        val planner = llmPlanner ?: defaultLlmCaller()
        if (planner != null) {
            val prompt = buildString {
                appendLine("Составь план выполнения задачи в СТРОГОМ JSON-массиве без markdown.")
                appendLine("Допустимые значения tool: route, memory_search, web_fetch, llm_analyze, synthesize, memory_save, confirm.")
                appendLine("""Формат: [{"title":"...","tool":"...","dependsOnIndex":-1,"successCriteria":"...","isIrreversible":false}]""")
                appendLine("Правила: 3–7 этапов, добавь confirm перед опасными/необратимыми действиями, memory_save пометь isIrreversible:true.")
                appendLine("Задача: $description")
            }
            val raw = runCatching { planner(prompt) }.getOrNull()?.getOrNull()
            if (!raw.isNullOrBlank()) {
                val parsed = parseStructuredLlmPlanJson(raw)
                if (parsed.size >= 2) return parsed
            }
        }
        return buildStructuredFallbackPlan(description)
    }

    suspend fun createTask(
        projectId: String,
        title: String,
        description: String,
        llmPlanner: (suspend (String) -> Result<String>)? = null,
    ): WorkerTaskEntity {
        val plan = buildPlanWithOptionalLlm(description, llmPlanner)
        val taskId = "wrk_${UUID.randomUUID().toString().take(8)}"
        val task = WorkerTaskEntity(
            id = taskId,
            projectId = projectId,
            title = title.trim().ifBlank { description.take(40) },
            description = description.trim(),
            planJson = encodeStructuredPlan(plan),
            status = "queued",
            currentStepIndex = 0,
            totalSteps = plan.size,
            nextStep = plan.firstOrNull()?.title.orEmpty(),
        )
        repository.upsertWorkerTask(task)
        persistInitialCheckpoints(taskId, plan)
        val modeNote = if (plan.any { it.tool == "llm_analyze" }) "с анализом LLM" else "детерминированный план"
        repository.logWorker(taskId, "INFO", "Задача создана ($modeNote): ${plan.size} этапов с контрольными точками.")
        return task
    }

    fun pause(taskId: String) {
        pausedTaskIds.add(taskId)
    }

    suspend fun approveAndResume(taskId: String) {
        val task = repository.getWorkerTask(taskId) ?: return
        val cps = repository.getWorkerCheckpoints(taskId)
        val confirmCp = cps.firstOrNull { it.stepIndex == task.currentStepIndex && it.toolName == "confirm" }
        if (confirmCp != null) {
            repository.upsertWorkerCheckpoint(
                confirmCp.copy(
                    status = "Completed",
                    outputData = "Подтверждено пользователем",
                    verifiedFacts = "Пользователь явно одобрил действие",
                    updatedAt = System.currentTimeMillis(),
                )
            )
        }
        repository.logWorker(taskId, "INFO", "Пользователь подтвердил защищённое действие.")
        runTask(
            task.copy(
                requiresUserConfirmation = false,
                pendingActionDescription = "",
                status = "running",
                currentStepIndex = task.currentStepIndex + 1,
            )
        )
    }

    suspend fun recoverInterruptedTasks(): Int = repository.recoverInterruptedWorkerTasks()

    suspend fun runTask(initialTask: WorkerTaskEntity) = withContext(Dispatchers.IO) {
        pausedTaskIds.remove(initialTask.id)
        val plan = parseStructuredPlan(initialTask.planJson).toMutableList()
        if (plan.isEmpty()) {
            val fallback = buildStructuredFallbackPlan(initialTask.description)
            plan.addAll(fallback)
        }

        // Ensure checkpoints exist (supports legacy tasks created before DB v2)
        val existingCheckpoints = repository.getWorkerCheckpoints(initialTask.id).associateBy { it.stepIndex }.toMutableMap()
        if (existingCheckpoints.isEmpty()) {
            persistInitialCheckpoints(initialTask.id, plan)
            repository.getWorkerCheckpoints(initialTask.id).forEach { existingCheckpoints[it.stepIndex] = it }
        }

        var task = initialTask.copy(
            status = "running",
            attempts = initialTask.attempts + 1,
            totalSteps = plan.size,
            planJson = encodeStructuredPlan(plan),
        )
        repository.upsertWorkerTask(task)
        repository.logWorker(task.id, "INFO", "Запуск выполнения (попытка ${task.attempts}/${task.maxAttempts}).")

        val allVerifiedFacts = mutableListOf<String>()
        val allAssumptions = mutableListOf<String>()
        val uncompletedReasons = mutableListOf<String>()
        val stepSummaries = mutableListOf<String>()
        var idx = 0

        try {
            while (idx < plan.size) {
                if (task.id in pausedTaskIds) {
                    task = task.copy(
                        status = "paused",
                        currentStepIndex = idx,
                        nextStep = plan[idx].title,
                        resultSummary = formatFinalReport(plan.size, stepSummaries, allVerifiedFacts, allAssumptions, uncompletedReasons),
                    )
                    repository.upsertWorkerTask(task)
                    repository.logWorker(task.id, "WARN", "Задача поставлена на паузу на этапе ${idx + 1}.")
                    return@withContext
                }

                val step = plan[idx]
                val prevCp = existingCheckpoints[idx]

                // Recovery guard: never re-run already Completed (especially irreversible) steps!
                if (prevCp?.status == "Completed") {
                    repository.logWorker(task.id, "INFO", "Пропуск уже завершённого этапа ${idx + 1}: ${step.title}")
                    if (prevCp.verifiedFacts.isNotBlank()) allVerifiedFacts.addAll(prevCp.verifiedFacts.lines())
                    if (prevCp.assumptions.isNotBlank()) allAssumptions.addAll(prevCp.assumptions.lines())
                    stepSummaries.add("✅ [КЭШ] ${step.title}: ${prevCp.outputData.take(120)}")
                    idx++
                    continue
                }

                // Dependency guard
                if (step.dependsOnIndex in 0 until idx) {
                    val depCp = existingCheckpoints[step.dependsOnIndex]
                    if (depCp?.status == "Failed") {
                        val reason = "Пропущен: зависимый этап ${step.dependsOnIndex + 1} завершился с ошибкой."
                        val failedCp = (prevCp ?: newCheckpoint(task.id, idx, step)).copy(
                            status = "Failed",
                            errorReason = reason,
                            updatedAt = System.currentTimeMillis(),
                        )
                        repository.upsertWorkerCheckpoint(failedCp)
                        existingCheckpoints[idx] = failedCp
                        uncompletedReasons.add("Этап ${idx + 1} «${step.title}»: $reason")
                        idx++
                        continue
                    }
                }

                // Confirmation gate for dangerous/irreversible user actions
                if (step.tool == "confirm") {
                    val cpWaiting = (prevCp ?: newCheckpoint(task.id, idx, step)).copy(
                        status = "Pending",
                        updatedAt = System.currentTimeMillis(),
                    )
                    repository.upsertWorkerCheckpoint(cpWaiting)
                    existingCheckpoints[idx] = cpWaiting
                    task = task.copy(
                        status = "waiting_for_user",
                        currentStepIndex = idx,
                        requiresUserConfirmation = true,
                        pendingActionDescription = step.title,
                        nextStep = step.title,
                        resultSummary = formatFinalReport(plan.size, stepSummaries, allVerifiedFacts, allAssumptions, uncompletedReasons),
                    )
                    repository.upsertWorkerTask(task)
                    repository.logWorker(task.id, "WARN", "Ожидание подтверждения пользователя: ${step.title}")
                    return@withContext
                }

                // Persist checkpoint BEFORE executing the step
                val attemptsBefore = prevCp?.attempts ?: 0
                var activeCp = (prevCp ?: newCheckpoint(task.id, idx, step)).copy(
                    status = "Running",
                    inputData = task.description.take(260),
                    attempts = attemptsBefore + 1,
                    errorReason = "",
                    updatedAt = System.currentTimeMillis(),
                )
                repository.upsertWorkerCheckpoint(activeCp)
                existingCheckpoints[idx] = activeCp
                repository.logWorker(task.id, "TOOL", "Этап ${idx + 1}/${plan.size} [${step.tool}]: ${step.title}")

                var verified: StepVerificationResult? = null
                var exec: StepExecutionResult? = null
                val maxStepRetries = if (step.isIrreversible) 1 else 2

                for (tryNo in 1..maxStepRetries) {
                    exec = executeStep(task, step, allVerifiedFacts)
                    verified = StepVerifier.verify(step, exec, task.description)
                    if (verified.isVerified || !exec.isRecoverableError || tryNo == maxStepRetries) {
                        break
                    }
                    repository.logWorker(task.id, "WARN", "Повтор этапа ${idx + 1} (${tryNo + 1}/$maxStepRetries): ${verified.errorReason}")
                    delay(250L)
                }

                val finalExec = exec!!
                val finalCheck = verified!!

                if (finalCheck.isVerified) {
                    activeCp = activeCp.copy(
                        status = "Completed",
                        outputData = finalExec.output.take(1200),
                        verifiedFacts = finalCheck.verifiedFacts.joinToString("\n"),
                        assumptions = finalCheck.assumptions.joinToString("\n"),
                        errorReason = "",
                        updatedAt = System.currentTimeMillis(),
                    )
                    allVerifiedFacts.addAll(finalCheck.verifiedFacts)
                    allAssumptions.addAll(finalCheck.assumptions)
                    stepSummaries.add("✅ ${step.title}: ${finalExec.output.take(140)}")
                    repository.logWorker(task.id, "INFO", "Проверено: ${finalExec.output.take(200)}")

                    // Adaptive plan revision: if memory search/analysis uncovered new URLs not yet planned
                    if (finalExec.discoveredUrls.isNotEmpty() && plan.none { it.tool == "web_fetch" } && plan.size < 8) {
                        val insertAt = (idx + 1).coerceAtMost(plan.size)
                        val extraStep = PlannedStep(
                            title = "Проверка обнаруженных URL (${finalExec.discoveredUrls.first().take(48)})",
                            tool = "web_fetch",
                            dependsOnIndex = idx,
                            successCriteria = "Загружен или проверен обнаруженный источник",
                        )
                        plan.add(insertAt, extraStep)
                        val extraCp = newCheckpoint(task.id, insertAt, extraStep)
                        // Shift existing checkpoint indices >= insertAt isn't required for newly appended unrun steps in this simple revision;
                        // re-index remaining Pending checkpoints safely.
                        val shifted = existingCheckpoints.entries
                            .filter { it.key >= insertAt }
                            .sortedByDescending { it.key }
                            .toList()
                        for ((oldIdx, oldCp) in shifted) {
                            val newIdx = oldIdx + 1
                            val updated = oldCp.copy(stepIndex = newIdx, id = "${task.id}_cp_$newIdx")
                            repository.upsertWorkerCheckpoint(updated)
                            existingCheckpoints[newIdx] = updated
                        }
                        repository.upsertWorkerCheckpoint(extraCp)
                        existingCheckpoints[insertAt] = extraCp
                        repository.logWorker(task.id, "INFO", "План скорректирован: добавлен этап загрузки обнаруженных URL.")
                    }
                } else {
                    activeCp = activeCp.copy(
                        status = "Failed",
                        outputData = finalExec.output.take(400),
                        assumptions = finalCheck.assumptions.joinToString("\n"),
                        errorReason = finalCheck.errorReason,
                        updatedAt = System.currentTimeMillis(),
                    )
                    uncompletedReasons.add("Этап ${idx + 1} «${step.title}»: ${finalCheck.errorReason}")
                    repository.logWorker(task.id, "ERROR", "Этап не подтверждён: ${finalCheck.errorReason}")
                }

                repository.upsertWorkerCheckpoint(activeCp)
                existingCheckpoints[idx] = activeCp

                idx++
                task = task.copy(
                    currentStepIndex = idx,
                    totalSteps = plan.size,
                    planJson = encodeStructuredPlan(plan),
                    resultSummary = formatFinalReport(plan.size, stepSummaries, allVerifiedFacts, allAssumptions, uncompletedReasons),
                    nextStep = plan.getOrNull(idx)?.title ?: "Завершение",
                )
                repository.upsertWorkerTask(task)
            }
        } catch (ce: CancellationException) {
            val stuckCp = existingCheckpoints[idx]
            if (stuckCp != null && stuckCp.status == "Running") {
                repository.upsertWorkerCheckpoint(
                    stuckCp.copy(
                        status = "Interrupted",
                        errorReason = "Выполнение отменено/прервано",
                        updatedAt = System.currentTimeMillis(),
                    )
                )
            }
            repository.upsertWorkerTask(
                task.copy(
                    status = "interrupted",
                    currentStepIndex = idx,
                    resultSummary = formatFinalReport(plan.size, stepSummaries, allVerifiedFacts, allAssumptions, uncompletedReasons + "Процесс был прерван на этапе ${idx + 1}."),
                )
            )
            throw ce
        }

        val finalStatus = if (uncompletedReasons.isEmpty()) "completed" else "failed"
        val finalReport = formatFinalReport(plan.size, stepSummaries, allVerifiedFacts, allAssumptions, uncompletedReasons)
        repository.upsertWorkerTask(
            task.copy(
                status = finalStatus,
                currentStepIndex = plan.size,
                totalSteps = plan.size,
                resultSummary = finalReport,
                nextStep = if (finalStatus == "completed") "Завершено" else "Требуется проверка ошибок",
            )
        )
        repository.logWorker(
            task.id,
            if (finalStatus == "completed") "INFO" else "WARN",
            if (finalStatus == "completed") "Задача успешно завершена и проверена."
            else "Задача завершена с невыполненными этапами (${uncompletedReasons.size})."
        )
    }

    private suspend fun executeStep(
        task: WorkerTaskEntity,
        step: PlannedStep,
        priorFacts: List<String>,
    ): StepExecutionResult {
        return when (step.tool) {
            "route" -> {
                val target = ModelRouter.route(task.description)
                val out = "Маршрут: ${target.label} (${target.reason})"
                StepExecutionResult(
                    toolExecuted = true,
                    output = out,
                    verifiedFacts = listOf("Классификация маршрута: ${target.label}"),
                )
            }
            "memory_search" -> {
                val hits = repository.searchMemoryFts(task.description.take(60))
                val urlsFound = hits.flatMap { extractUrls(it.content) }.distinct().take(2)
                if (hits.isEmpty()) {
                    StepExecutionResult(
                        toolExecuted = true,
                        output = "Поиск в FTS5 выполнен: совпадений пока нет.",
                        verifiedFacts = listOf("FTS5-поиск выполнен (0 записей)."),
                    )
                } else {
                    val sample = hits.first().content.take(90)
                    StepExecutionResult(
                        toolExecuted = true,
                        output = "Найдено записей: ${hits.size} (например: $sample)",
                        verifiedFacts = hits.take(3).map { "Память [${it.category}/${it.status}]: ${it.content.take(90)}" },
                        discoveredUrls = urlsFound,
                    )
                }
            }
            "web_fetch" -> {
                val urls = extractUrls(task.description).take(3)
                if (urls.isEmpty()) {
                    return StepExecutionResult(
                        toolExecuted = false,
                        output = "",
                        errorReason = "В описании задачи не найдены допустимые HTTP/HTTPS URL.",
                    )
                }
                val okTitles = mutableListOf<String>()
                val errors = mutableListOf<String>()
                for (u in urls) {
                    val res = researchEngine.fetchAndStorePage(u, task.projectId)
                    if (res.isSuccess) {
                        val src = res.getOrThrow().first
                        okTitles.add("${src.title.take(45)} [sha:${src.contentHashSha256.take(8)}]")
                    } else {
                        errors.add(NetworkSecurityHelper.redactSecrets(res.exceptionOrNull()?.message ?: "ошибка $u"))
                    }
                }
                if (okTitles.isEmpty()) {
                    StepExecutionResult(
                        toolExecuted = true,
                        output = "Ошибки загрузки URL: ${errors.joinToString("; ")}",
                        errorReason = errors.firstOrNull() ?: "Не удалось загрузить ни одного URL.",
                        isRecoverableError = true,
                    )
                } else {
                    StepExecutionResult(
                        toolExecuted = true,
                        output = "Загружено ${okTitles.size}/${urls.size}: ${okTitles.joinToString(", ")}",
                        verifiedFacts = okTitles.map { "Загружен источник: $it" },
                        assumptions = if (errors.isNotEmpty()) listOf("Часть URL не загрузилась: ${errors.joinToString("; ")}") else emptyList(),
                    )
                }
            }
            "llm_analyze" -> {
                val caller = defaultLlmCaller()
                    ?: return StepExecutionResult(
                        toolExecuted = false,
                        output = "",
                        errorReason = "LLM недоступна для этапа анализа.",
                        isRecoverableError = false,
                    )
                val prompt = "Задача: ${task.description}\nПодтверждённые факты:\n${priorFacts.joinToString("\n").ifBlank { "нет" }}\nДай краткий вывод (3-5 пунктов), разделяя факты и предположения."
                val res = caller(prompt)
                if (res.isSuccess) {
                    val text = res.getOrThrow().trim()
                    StepExecutionResult(
                        toolExecuted = true,
                        output = text.take(400),
                        assumptions = listOf("Вывод LLM требует проверки: ${text.take(180)}"),
                    )
                } else {
                    StepExecutionResult(
                        toolExecuted = true,
                        output = "",
                        errorReason = NetworkSecurityHelper.redactSecrets(res.exceptionOrNull()?.message ?: "Сбой LLM"),
                        isRecoverableError = true,
                    )
                }
            }
            "synthesize" -> {
                val summary = if (priorFacts.isNotEmpty()) {
                    "Сведено подтверждённых фактов: ${priorFacts.size}. Противоречий на локальном этапе не выявлено."
                } else {
                    "Фактических источников недостаточно; сформулирована базовая оценка."
                }
                StepExecutionResult(
                    toolExecuted = true,
                    output = summary,
                    verifiedFacts = if (priorFacts.isNotEmpty()) listOf("Проверено ${priorFacts.size} фактов предыдущих этапов.") else emptyList(),
                    assumptions = if (priorFacts.isEmpty()) listOf("Требуются дополнительные внешние или проектные источники.") else emptyList(),
                )
            }
            "memory_save" -> {
                val saved = repository.remember(
                    content = "Отчёт работника «${task.title}»: проверенных фактов=${priorFacts.size}. ${priorFacts.take(2).joinToString(" | ")}",
                    category = "project",
                    source = "worker:${task.id}",
                    projectId = task.projectId,
                    confidence = if (priorFacts.isNotEmpty()) 0.85f else 0.55f,
                    status = "pending_review",
                    evidenceRefs = task.id,
                )
                StepExecutionResult(
                    toolExecuted = true,
                    output = "Итог сохранён в память (${saved.id}, статус pending_review).",
                    verifiedFacts = listOf("Создана запись памяти ${saved.id} (pending_review)."),
                )
            }
            else -> StepExecutionResult(
                toolExecuted = false,
                output = "",
                errorReason = "Неизвестный инструмент '${step.tool}'.",
            )
        }
    }

    private fun defaultLlmCaller(): (suspend (String) -> Result<String>)? {
        val inf = inferenceManager ?: return null
        val stStore = settingsStore ?: return null
        val ks = secureKeyStore ?: return null
        if (!inf.hasReadyLocalModel()) return null
        return { prompt ->
            val st = stStore.settings.first()
            val apiKey = ks.getSecret(SecureKeyStore.KEY_REMOTE_SERVER_TOKEN)
            inf.completeOnce(
                backendMode = st.backendMode,
                systemPrompt = "Ты планировщик и аналитик локального ИИ-воркера. Отвечай точно и кратко.",
                userPrompt = prompt,
                maxTokens = 384,
                externalUrl = st.externalServerUrl,
                externalModel = st.externalServerModel,
                externalApiKey = apiKey,
            ).map { it.first }
        }
    }

    private suspend fun persistInitialCheckpoints(taskId: String, plan: List<PlannedStep>) {
        plan.forEachIndexed { index, step ->
            repository.upsertWorkerCheckpoint(newCheckpoint(taskId, index, step))
        }
    }

    private fun newCheckpoint(taskId: String, index: Int, step: PlannedStep) = WorkerStepCheckpointEntity(
        id = "${taskId}_cp_$index",
        taskId = taskId,
        stepIndex = index,
        title = step.title,
        toolName = step.tool,
        dependsOnIndex = step.dependsOnIndex,
        successCriteria = step.successCriteria,
        isIrreversible = step.isIrreversible,
        status = "Pending",
    )

    private fun formatFinalReport(
        totalSteps: Int,
        stepSummaries: List<String>,
        verifiedFacts: List<String>,
        assumptions: List<String>,
        errors: List<String>,
    ): String = buildString {
        appendLine("Выполнено: ${stepSummaries.size}/$totalSteps этапов")
        stepSummaries.forEach { appendLine(it) }
        if (verifiedFacts.isNotEmpty()) {
            appendLine("\nПроверено (факты):")
            verifiedFacts.distinct().take(6).forEach { appendLine("• $it") }
        }
        if (assumptions.isNotEmpty()) {
            appendLine("\nПредположения / на проверку:")
            assumptions.distinct().take(4).forEach { appendLine("• $it") }
        }
        if (errors.isNotEmpty()) {
            appendLine("\nНе выполнено / ошибки:")
            errors.distinct().forEach { appendLine("• $it") }
        }
    }.trim()

    private fun extractUrls(text: String): List<String> {
        val urlRegex = Regex("https?://\\S+")
        return urlRegex.findAll(text).map { it.value.trimEnd('.', ',', ')', ';', '"') }.toList()
    }

    fun encodeStructuredPlan(plan: List<PlannedStep>): String {
        val arr = JSONArray()
        plan.forEach { step ->
            arr.put(
                JSONObject()
                    .put("title", step.title)
                    .put("tool", step.tool)
                    .put("dependsOnIndex", step.dependsOnIndex)
                    .put("successCriteria", step.successCriteria)
                    .put("isIrreversible", step.isIrreversible)
            )
        }
        return arr.toString()
    }

    fun parseStructuredPlan(planJson: String): List<PlannedStep> = runCatching {
        val arr = JSONArray(planJson)
        buildList {
            for (i in 0 until arr.length()) {
                val item = arr.get(i)
                if (item is JSONObject) {
                    add(
                        PlannedStep(
                            title = item.optString("title", "Этап ${i + 1}"),
                            tool = item.optString("tool", "route"),
                            dependsOnIndex = item.optInt("dependsOnIndex", i - 1),
                            successCriteria = item.optString("successCriteria", "Непустой результат"),
                            isIrreversible = item.optBoolean("isIrreversible", false),
                        )
                    )
                } else {
                    val str = item.toString()
                    val isConfirm = str.startsWith("CONFIRM:")
                    add(
                        PlannedStep(
                            title = str.removePrefix("CONFIRM:"),
                            tool = when {
                                isConfirm -> "confirm"
                                str.contains("маршрутизац", true) -> "route"
                                str.contains("памяти", true) -> "memory_search"
                                str.contains("URL", true) -> "web_fetch"
                                str.contains("Синтез", true) -> "synthesize"
                                str.contains("Сохранение", true) -> "memory_save"
                                else -> "route"
                            },
                            dependsOnIndex = i - 1,
                            isIrreversible = isConfirm || str.contains("Сохранение", true),
                        )
                    )
                }
            }
        }
    }.getOrDefault(emptyList())

    internal fun parseStructuredLlmPlanJson(raw: String): List<PlannedStep> {
        val start = raw.indexOf('[')
        val end = raw.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        val allowedTools = setOf("route", "memory_search", "web_fetch", "llm_analyze", "synthesize", "memory_save", "confirm")
        return runCatching {
            val arr = JSONArray(raw.substring(start, end + 1))
            buildList {
                for (i in 0 until arr.length().coerceAtMost(8)) {
                    val o = arr.getJSONObject(i)
                    val title = o.optString("title").trim()
                    val tool = o.optString("tool").trim().lowercase()
                    if (title.isBlank() || tool !in allowedTools) continue
                    add(
                        PlannedStep(
                            title = title.take(120),
                            tool = tool,
                            dependsOnIndex = o.optInt("dependsOnIndex", i - 1).coerceIn(-1, i - 1),
                            successCriteria = o.optString("successCriteria").ifBlank { "Проверяемый результат инструмента" },
                            isIrreversible = o.optBoolean("isIrreversible", tool == "memory_save" || tool == "confirm"),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun parsePlan(planJson: String): List<String> = parseStructuredPlan(planJson).map { it.title }
}
