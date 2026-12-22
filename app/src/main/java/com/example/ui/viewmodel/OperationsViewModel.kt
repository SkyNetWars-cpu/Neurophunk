package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.NexusLocalApp
import com.example.core.DeviceTelemetry
import com.example.core.MemoryEstimator
import com.example.core.PerformanceProfile
import com.example.core.RamRequirementEstimate
import com.example.core.SecureKeyStore
import com.example.data.db.BenchmarkResultEntity
import com.example.data.db.DocumentRecordEntity
import com.example.data.db.ModelEntity
import com.example.data.db.ResearchSourceEntity
import com.example.data.db.ResearchTaskEntity
import com.example.data.db.SkillEntity
import com.example.data.db.SystemPromptEntity
import com.example.data.db.WorkerLogEntity
import com.example.data.db.WorkerStepCheckpointEntity
import com.example.data.db.WorkerTaskEntity
import com.example.domain.engine.BinaryAnalysisReport
import com.example.domain.engine.BinaryAnalyzerEngine
import com.example.domain.engine.DownloadProgress
import com.example.domain.engine.GgufParser
import com.example.domain.engine.HfGgufFile
import com.example.domain.engine.HfModelCandidate
import com.example.domain.engine.LoadedDocument
import com.example.domain.engine.ResearchRunState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class OperationsViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as NexusLocalApp).container
    private val repo = container.repository
    private val settingsStore = container.settingsStore
    private val keyStore = container.secureKeyStore
    private val resourceMonitor = container.resourceMonitor
    private val downloadManager = container.modelDownloadManager
    private val inference = container.inferenceManager
    private val researchEngine = container.webResearchEngine
    private val workerEngine = container.workerEngine
    private val docEngine = container.documentLabEngine
    private val backupEngine = container.backupRestoreEngine

    val installedModels: StateFlow<List<ModelEntity>> = repo.observeModels()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val downloadProgress: StateFlow<DownloadProgress> = downloadManager.progress
    val researchRunState: StateFlow<ResearchRunState> = researchEngine.runState

    private val _telemetry = MutableStateFlow(resourceMonitor.snapshot())
    val telemetry: StateFlow<DeviceTelemetry> = _telemetry.asStateFlow()

    private val _hfResults = MutableStateFlow<List<HfModelCandidate>>(emptyList())
    val hfResults: StateFlow<List<HfModelCandidate>> = _hfResults.asStateFlow()

    private val _hfSearching = MutableStateFlow(false)
    val hfSearching: StateFlow<Boolean> = _hfSearching.asStateFlow()

    private val _selectedRepoFiles = MutableStateFlow<Pair<String, List<HfGgufFile>>?>(null)
    val selectedRepoFiles: StateFlow<Pair<String, List<HfGgufFile>>?> = _selectedRepoFiles.asStateFlow()

    private val _serverTestStatus = MutableStateFlow("")
    val serverTestStatus: StateFlow<String> = _serverTestStatus.asStateFlow()

    private val _statusBanner = MutableStateFlow("")
    val statusBanner: StateFlow<String> = _statusBanner.asStateFlow()

    // Research
    val researchTasks: StateFlow<List<ResearchTaskEntity>> = repo.observeResearchTasks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val researchSources: StateFlow<List<ResearchSourceEntity>> = repo.observeResearchSources()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Worker
    val workerTasks: StateFlow<List<WorkerTaskEntity>> = repo.observeWorkerTasks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val _selectedWorkerId = MutableStateFlow("")
    val selectedWorkerLogs: StateFlow<List<WorkerLogEntity>> = _selectedWorkerId
        .flatMapLatest { id -> if (id.isBlank()) flowOf(emptyList()) else repo.observeWorkerLogs(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val selectedWorkerCheckpoints: StateFlow<List<WorkerStepCheckpointEntity>> = _selectedWorkerId
        .flatMapLatest { id -> if (id.isBlank()) flowOf(emptyList()) else repo.observeWorkerCheckpoints(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Benchmarks
    val benchmarks: StateFlow<List<BenchmarkResultEntity>> = repo.observeBenchmarks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val _benchmarkRunning = MutableStateFlow(false)
    val benchmarkRunning: StateFlow<Boolean> = _benchmarkRunning.asStateFlow()
    private val _benchmarkStatus = MutableStateFlow("")
    val benchmarkStatus: StateFlow<String> = _benchmarkStatus.asStateFlow()

    // Prompts & Skills
    val prompts: StateFlow<List<SystemPromptEntity>> = repo.observePrompts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val skills: StateFlow<List<SkillEntity>> = repo.observeSkills()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Document Lab
    val documentRecords: StateFlow<List<DocumentRecordEntity>> = repo.observeDocuments()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val _activeDocument = MutableStateFlow<LoadedDocument?>(null)
    val activeDocument: StateFlow<LoadedDocument?> = _activeDocument.asStateFlow()
    private val _docDiffResult = MutableStateFlow("")
    val docDiffResult: StateFlow<String> = _docDiffResult.asStateFlow()

    // Binary Analyzer
    private val _binaryReport = MutableStateFlow<BinaryAnalysisReport?>(null)
    val binaryReport: StateFlow<BinaryAnalysisReport?> = _binaryReport.asStateFlow()
    private val _binaryBytes = MutableStateFlow<ByteArray?>(null)
    private val _binaryDiffResult = MutableStateFlow("")
    val binaryDiffResult: StateFlow<String> = _binaryDiffResult.asStateFlow()
    private val _hexOffset = MutableStateFlow(0)
    val hexOffset: StateFlow<Int> = _hexOffset.asStateFlow()

    init {
        viewModelScope.launch {
            while (true) {
                _telemetry.value = resourceMonitor.snapshot()
                delay(4000L)
            }
        }
    }

    fun clearBanner() { _statusBanner.value = "" }
    fun refreshTelemetry() { _telemetry.value = resourceMonitor.snapshot() }
    fun formatBytes(bytes: Long): String = resourceMonitor.formatBytes(bytes)

    // --- Hugging Face & Local GGUF Models ---
    fun searchHuggingFace(query: String) {
        viewModelScope.launch {
            _hfSearching.value = true
            val res = downloadManager.searchHuggingFace(query)
            _hfSearching.value = false
            res.onSuccess { _hfResults.value = it }
                .onFailure { _statusBanner.value = "Ошибка поиска HF: ${it.message}" }
        }
    }

    fun loadRepoFiles(repoId: String) {
        viewModelScope.launch {
            downloadManager.listRepoGgufFiles(repoId)
                .onSuccess { _selectedRepoFiles.value = repoId to it }
                .onFailure { _statusBanner.value = "Ошибка списка файлов: ${it.message}" }
        }
    }

    fun clearRepoFiles() { _selectedRepoFiles.value = null }

    fun downloadGgufModel(repoId: String, file: HfGgufFile) {
        viewModelScope.launch {
            val res = downloadManager.downloadResumable(
                url = file.downloadUrl,
                fileName = file.fileName,
                expectedSize = file.sizeBytes,
                expectedSha256 = file.sha256,
            )
            res.onSuccess { localFile ->
                registerLocalModelFile(localFile, repoId, file.downloadUrl, file.sha256, shaVerified = file.sha256.isNotBlank())
                _statusBanner.value = "Модель установлена и проверена: ${localFile.name}"
            }.onFailure { e ->
                _statusBanner.value = e.message ?: "Загрузка прервана"
            }
        }
    }

    fun downloadPresetModel(preset: com.example.domain.engine.RecommendedModelPreset) {
        viewModelScope.launch {
            _statusBanner.value = "Подготовка загрузки ${preset.title}…"
            val treeFiles = downloadManager.listRepoGgufFiles(preset.repoId).getOrNull().orEmpty()
            val matched = treeFiles.firstOrNull { it.fileName.equals(preset.defaultFileName, ignoreCase = true) }
                ?: treeFiles.firstOrNull { it.fileName.contains("q4_k_m", ignoreCase = true) }
                ?: HfGgufFile(
                    fileName = preset.defaultFileName,
                    sizeBytes = preset.approxSizeBytes,
                    downloadUrl = preset.directDownloadUrl,
                    sha256 = "",
                )
            downloadGgufModel(preset.repoId, matched)
        }
    }

    fun cancelDownload() { downloadManager.cancelCurrent() }

    fun importLocalGgufUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val app = getApplication<Application>()
                var fileName = "imported_model.gguf"
                app.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) fileName = c.getString(idx) ?: fileName
                    }
                }
                val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val dest = File(downloadManager.modelsDir, safeName)
                app.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { out -> input.copyTo(out) }
                } ?: error("Не удалось прочитать GGUF")
                val sha = downloadManager.computeFileSha256(dest)
                registerLocalModelFile(dest, "local_saf", "", sha, shaVerified = true)
                _statusBanner.value = "GGUF импортирован: $safeName"
            }.onFailure { e ->
                _statusBanner.value = "Ошибка импорта GGUF: ${e.message}"
            }
        }
    }

    private suspend fun registerLocalModelFile(
        file: File,
        repoId: String,
        url: String,
        sha256: String,
        shaVerified: Boolean,
    ) {
        val snap = resourceMonitor.snapshot()
        val meta = GgufParser.parseFile(file)
        val (compatible, note) = GgufParser.checkCompatibility(
            meta = meta,
            availableRamBytes = snap.availableRamBytes,
            totalRamBytes = snap.totalRamBytes,
            isArm64 = snap.isArm64,
        )
        val quant = meta.quantizationLabel.ifBlank { GgufParser.inferQuantFromFilename(file.name) }
        val entity = ModelEntity(
            id = "mdl_${UUID.randomUUID().toString().take(8)}",
            displayName = meta.modelName.ifBlank { file.nameWithoutExtension },
            fileName = file.name,
            localPath = file.absolutePath,
            repoId = repoId,
            downloadUrl = url,
            fileSizeBytes = file.length(),
            expectedSha256 = sha256,
            actualSha256 = sha256,
            shaVerified = shaVerified,
            architecture = meta.architecture,
            ggufVersion = meta.version,
            tensorCount = meta.tensorCount,
            trainedContextLength = meta.trainedContextLength,
            quantization = quant,
            isCompatible = compatible,
            compatibilityNote = note,
            threads = snap.recommendedThreads,
            contextLength = meta.trainedContextLength.takeIf { it in 512..4096 } ?: 2048,
        )
        repo.upsertModel(entity)
    }

    fun estimateModelRam(model: ModelEntity): RamRequirementEstimate {
        val snap = _telemetry.value
        return MemoryEstimator.estimateForModel(model, snap.availableRamBytes, snap.totalRamBytes)
    }

    fun applyPerformanceProfile(model: ModelEntity, profile: PerformanceProfile) {
        viewModelScope.launch {
            val updated = model.copy(
                threads = profile.recommendedThreads,
                contextLength = profile.recommendedContext,
                batchSize = profile.recommendedBatchSize,
            )
            repo.upsertModel(updated)
            _statusBanner.value = "Профиль «${profile.label}» применён к ${model.displayName}"
        }
    }

    fun loadModelIntoRuntime(model: ModelEntity, bypassRamWarning: Boolean = false) {
        viewModelScope.launch {
            _statusBanner.value = "Загрузка ${model.displayName}…"
            val res = inference.loadLocalModel(model, bypassRamWarning = bypassRamWarning)
            res.onSuccess { loadMs ->
                settingsStore.setActiveModelId(model.id)
                _statusBanner.value = "Модель загружена за ${loadMs} мс: ${model.displayName}"
            }.onFailure { e ->
                _statusBanner.value = e.message ?: "Ошибка загрузки"
            }
        }
    }

    fun unloadModel() {
        viewModelScope.launch {
            val unloadMs = inference.unloadLocalModel()
            _statusBanner.value = "Модель выгружена из RAM (${unloadMs} мс)"
        }
    }

    fun runThreadBenchmark(model: ModelEntity? = null) {
        val target = model ?: installedModels.value.firstOrNull { it.id == inference.state.value.loadedModelId }
            ?: installedModels.value.firstOrNull()
        if (target == null) {
            _benchmarkStatus.value = "Нет установленной GGUF-модели для бенчмарка."
            return
        }
        if (_benchmarkRunning.value) return
        viewModelScope.launch {
            _benchmarkRunning.value = true
            _benchmarkStatus.value = "Подготовка бенчмарка (${target.displayName})…"
            val results = inference.runThreadBenchmark(
                model = target,
                threadCounts = listOf(4, 6, 8),
                onProgress = { msg -> _benchmarkStatus.value = msg },
            )
            results.forEach { repo.insertBenchmark(it) }
            val best = results.filter { it.errorMessage.isBlank() }.maxByOrNull { it.tokensPerSecond }
            if (best != null) {
                repo.upsertModel(target.copy(lastTokensPerSec = best.tokensPerSecond))
                _benchmarkStatus.value = "Лучший результат: ${best.threads}T → ${"%.1f".format(best.tokensPerSecond)} tok/s (TTFT ${best.ttftMs} мс)"
            }
            _benchmarkRunning.value = false
        }
    }

    fun clearBenchmarks() {
        viewModelScope.launch { repo.clearBenchmarks() }
    }

    fun updateModelConfig(model: ModelEntity) {
        viewModelScope.launch {
            repo.upsertModel(model)
            _statusBanner.value = "Параметры сохранены для ${model.displayName}"
        }
    }

    fun deleteModel(model: ModelEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            if (inference.state.value.loadedModelId == model.id) inference.unloadLocalModel()
            runCatching { File(model.localPath).delete() }
            repo.deleteModel(model.id)
            _statusBanner.value = "Модель удалена: ${model.displayName}"
        }
    }

    // --- External Server (Encrypted Keystore) ---
    fun saveAndTestExternalServer(url: String, model: String, apiKey: String) {
        viewModelScope.launch {
            settingsStore.setExternalServer(url, model)
            if (apiKey.isNotBlank()) keyStore.putSecret(SecureKeyStore.KEY_REMOTE_SERVER_TOKEN, apiKey)
            val savedKey = keyStore.getSecret(SecureKeyStore.KEY_REMOTE_SERVER_TOKEN)
            _serverTestStatus.value = "Проверка соединения…"
            val res = inference.testExternalServer(url, savedKey)
            res.onSuccess { models ->
                val hint = if (models.isEmpty()) "доступен (/v1/models пуст)" else "модели: ${models.take(4).joinToString(", ")}"
                _serverTestStatus.value = "OK — $hint"
                if (models.isNotEmpty() && model.isBlank()) settingsStore.setExternalServer(url, models.first())
            }.onFailure { e ->
                _serverTestStatus.value = "Ошибка: ${e.message}"
            }
        }
    }

    fun saveSearchApiConfig(endpoint: String, apiKey: String) {
        viewModelScope.launch {
            settingsStore.setSearchApiEndpoint(endpoint)
            if (apiKey.isNotBlank()) keyStore.putSecret(SecureKeyStore.KEY_SEARCH_API_KEY, apiKey)
            _statusBanner.value = "Настройки поискового API сохранены"
        }
    }

    // --- Web Research ---
    fun fetchSingleUrl(url: String) {
        if (url.isBlank()) return
        viewModelScope.launch {
            val st = settingsStore.settings.first()
            _statusBanner.value = "Загрузка страницы…"
            researchEngine.fetchAndStorePage(url, st.activeProjectId)
                .onSuccess { (src, _) -> _statusBanner.value = "Сохранено: ${src.title}" }
                .onFailure { e -> _statusBanner.value = "Ошибка: ${e.message}" }
        }
    }

    fun startSilentResearch(seedUrl: String, maxPages: Int, maxDepth: Int, domainFilter: String) {
        if (seedUrl.isBlank()) return
        viewModelScope.launch {
            val st = settingsStore.settings.first()
            val task = ResearchTaskEntity(
                id = "res_${UUID.randomUUID().toString().take(8)}",
                projectId = st.activeProjectId,
                query = seedUrl.trim(),
                mode = "silent",
                status = "queued",
                maxPages = maxPages.coerceIn(1, 20),
                maxDepth = maxDepth.coerceIn(0, 3),
                domainFilter = domainFilter.trim(),
            )
            repo.upsertResearchTask(task)
            researchEngine.runSilentResearch(task, listOf(seedUrl.trim()), st.silentResearchDelayMs)
        }
    }

    fun stopSilentResearch() { researchEngine.stop() }
    fun deleteResearchSource(id: String) { viewModelScope.launch { repo.deleteResearchSource(id) } }

    // --- Worker Engine ---
    fun selectWorkerTask(id: String) { _selectedWorkerId.value = id }

    fun createAndRunWorkerTask(title: String, description: String) {
        if (description.isBlank()) return
        viewModelScope.launch {
            val st = settingsStore.settings.first()
            val task = workerEngine.createTask(st.activeProjectId, title, description)
            _selectedWorkerId.value = task.id
            workerEngine.runTask(task)
        }
    }

    fun resumeWorkerTask(task: WorkerTaskEntity) {
        viewModelScope.launch { workerEngine.runTask(task) }
    }

    fun approveWorkerTask(taskId: String) {
        viewModelScope.launch { workerEngine.approveAndResume(taskId) }
    }

    fun pauseWorkerTask(taskId: String) { workerEngine.pause(taskId) }
    fun deleteWorkerTask(taskId: String) { viewModelScope.launch { repo.deleteWorkerTask(taskId) } }
    fun recoverWorkerTasks() {
        viewModelScope.launch {
            val count = workerEngine.recoverInterruptedTasks()
            _statusBanner.value = if (count > 0) "Обнаружено прерванных задач/этапов: $count" else "Прерванных задач не обнаружено"
        }
    }

    // --- System Prompts & Skills ---
    fun savePrompt(prompt: SystemPromptEntity) {
        viewModelScope.launch { repo.upsertPrompt(prompt.copy(version = prompt.version + 1)) }
    }

    fun togglePrompt(prompt: SystemPromptEntity) {
        viewModelScope.launch { repo.upsertPrompt(prompt.copy(isEnabled = !prompt.isEnabled)) }
    }

    fun deletePrompt(id: String) { viewModelScope.launch { repo.deletePrompt(id) } }

    suspend fun getMergedPromptPreview(profileId: String): String {
        val st = settingsStore.settings.first()
        return repo.buildMergedSystemPrompt(profileId, st.activeProjectId)
    }

    fun toggleSkill(skill: SkillEntity) {
        viewModelScope.launch { repo.upsertSkill(skill.copy(isEnabled = !skill.isEnabled)) }
    }

    fun addSkill(name: String, description: String, instructions: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repo.upsertSkill(
                SkillEntity(
                    id = "skill_${UUID.randomUUID().toString().take(8)}",
                    name = name.trim(),
                    description = description.trim(),
                    systemInstructions = instructions.trim(),
                    isEnabled = true,
                    isBuiltIn = false,
                )
            )
            _statusBanner.value = "Навык установлен: $name"
        }
    }

    fun deleteSkill(id: String) { viewModelScope.launch { repo.deleteSkill(id) } }

    // --- Document Lab ---
    fun importDocument(uri: Uri) {
        viewModelScope.launch {
            val st = settingsStore.settings.first()
            docEngine.loadFromUri(uri)
                .onSuccess { doc ->
                    _activeDocument.value = doc
                    repo.upsertDocument(
                        DocumentRecordEntity(
                            id = "doc_${UUID.randomUUID().toString().take(8)}",
                            projectId = st.activeProjectId,
                            fileName = doc.fileName,
                            extension = doc.extension,
                            sizeBytes = doc.sizeBytes,
                            sha256 = doc.sha256,
                            uriString = doc.uriString,
                            summary = doc.summary,
                            extractedPreview = doc.contentText.take(600),
                        )
                    )
                }
                .onFailure { _statusBanner.value = "Ошибка чтения документа: ${it.message}" }
        }
    }

    fun compareDocumentWith(uri: Uri) {
        val current = _activeDocument.value ?: return
        viewModelScope.launch {
            docEngine.loadFromUri(uri)
                .onSuccess { other ->
                    _docDiffResult.value = "Сравнение: ${current.fileName} vs ${other.fileName}\n\n" +
                        docEngine.diffLines(current.contentText, other.contentText)
                }
                .onFailure { _statusBanner.value = "Ошибка сравнения: ${it.message}" }
        }
    }

    fun exportTextToUri(uri: Uri, content: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                getApplication<Application>().contentResolver.openOutputStream(uri)?.use {
                    it.write(content.toByteArray(Charsets.UTF_8))
                }
                _statusBanner.value = "Результат экспортирован"
            }.onFailure { _statusBanner.value = "Ошибка экспорта: ${it.message}" }
        }
    }

    // --- Binary Format Analyzer ---
    fun inspectBinaryUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val app = getApplication<Application>()
                var name = "sample.bin"
                app.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) name = c.getString(idx) ?: name
                    }
                }
                val bytes = app.contentResolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    val maxBytes = 2 * 1024 * 1024
                    while (total < maxBytes) {
                        val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.toByteArray()
                } ?: error("Не удалось прочитать бинарный файл")

                _binaryBytes.value = bytes
                _hexOffset.value = 0
                _binaryReport.value = BinaryAnalyzerEngine.analyze(name, bytes, 0)
            }.onFailure { _statusBanner.value = "Ошибка анализа: ${it.message}" }
        }
    }

    fun pageHexOffset(delta: Int) {
        val bytes = _binaryBytes.value ?: return
        val report = _binaryReport.value ?: return
        val next = (_hexOffset.value + delta).coerceIn(0, (bytes.size - 512).coerceAtLeast(0))
        _hexOffset.value = next
        _binaryReport.value = report.copy(hexPreview = BinaryAnalyzerEngine.formatHexPreview(bytes, next, 512))
    }

    fun diffBinaryWith(uri: Uri) {
        val base = _binaryBytes.value ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val other = getApplication<Application>().contentResolver.openInputStream(uri)?.use {
                    it.readBytes().take(512 * 1024).toByteArray()
                } ?: error("Не удалось открыть второй файл")
                _binaryDiffResult.value = BinaryAnalyzerEngine.diffBinaries(base, other)
            }.onFailure { _statusBanner.value = "Ошибка сравнения: ${it.message}" }
        }
    }

    // --- Backup & Restore ---
    fun exportBackup(uri: Uri) {
        viewModelScope.launch {
            backupEngine.exportToUri(uri)
                .onSuccess { _statusBanner.value = it }
                .onFailure { _statusBanner.value = "Ошибка бэкапа: ${it.message}" }
        }
    }

    fun importBackup(uri: Uri) {
        viewModelScope.launch {
            backupEngine.importFromUri(uri)
                .onSuccess { _statusBanner.value = it }
                .onFailure { _statusBanner.value = "Ошибка восстановления: ${it.message}" }
        }
    }

    fun unloadAndFreeMemory() {
        viewModelScope.launch {
            inference.unloadLocalModel()
            researchEngine.stop()
            System.gc()
            _telemetry.value = resourceMonitor.snapshot()
            _statusBanner.value = "Режим экономии RAM: модель выгружена, фоновые задачи остановлены."
        }
    }
}
