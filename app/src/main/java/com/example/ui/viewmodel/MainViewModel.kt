package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.NexusLocalApp
import com.example.core.AppSettings
import com.example.core.InferenceBackendMode
import com.example.core.SecureKeyStore
import com.example.core.ThemeMode
import com.example.data.db.ChatMessageEntity
import com.example.data.db.ChatSessionEntity
import com.example.data.db.ContextSummaryEntity
import com.example.data.db.DatasetEntryEntity
import com.example.data.db.FeedbackRuleEntity
import com.example.data.db.MemoryEntity
import com.example.data.db.ProjectEntity
import com.example.data.db.SystemPromptEntity
import com.example.domain.engine.ChatTurn
import com.example.domain.engine.ContextEngine
import com.example.domain.engine.ContextUsage
import com.example.domain.engine.InferenceStreamEvent
import com.example.domain.engine.ModelRouter
import com.example.domain.engine.RuntimeState
import com.example.domain.engine.SpeechState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

data class CompanionTurn(
    val speaker: String,
    val content: String,
    val tokens: Int,
)

data class CompanionState(
    val isRunning: Boolean = false,
    val topic: String = "",
    val roleA: String = "Исследователь",
    val roleB: String = "Критик",
    val maxTurns: Int = 6,
    val maxTokensBudget: Int = 1800,
    val turns: List<CompanionTurn> = emptyList(),
    val summary: String = "",
    val statusNote: String = "",
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as NexusLocalApp).container
    private val repo = container.repository
    private val settingsStore = container.settingsStore
    private val inference = container.inferenceManager
    private val feedback = container.feedbackLearningEngine
    val speech = container.speechController

    val settings: StateFlow<AppSettings> = settingsStore.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    val runtimeState: StateFlow<RuntimeState> = inference.state
    val speechState: StateFlow<SpeechState> = speech.state

    val projects: StateFlow<List<ProjectEntity>> = repo.observeProjects()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val prompts: StateFlow<List<SystemPromptEntity>> = repo.observePrompts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _activeSessionId = MutableStateFlow("")
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    val sessions: StateFlow<List<ChatSessionEntity>> = settings
        .flatMapLatest { repo.observeSessions(it.activeProjectId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeMessages: StateFlow<List<ChatMessageEntity>> = _activeSessionId
        .flatMapLatest { id -> if (id.isBlank()) flowOf(emptyList()) else repo.observeActiveMessages(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val summaries: StateFlow<List<ContextSummaryEntity>> = _activeSessionId
        .flatMapLatest { id -> if (id.isBlank()) flowOf(emptyList()) else repo.observeSummaries(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()

    private val _toastMessage = MutableStateFlow("")
    val toastMessage: StateFlow<String> = _toastMessage.asStateFlow()

    private val _lastRoutingHint = MutableStateFlow("")
    val lastRoutingHint: StateFlow<String> = _lastRoutingHint.asStateFlow()

    private val _showArchivedMemories = MutableStateFlow(false)
    val memories: StateFlow<List<MemoryEntity>> = _showArchivedMemories
        .flatMapLatest { repo.observeMemories(includeArchived = it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _memorySearchResults = MutableStateFlow<List<MemoryEntity>?>(null)
    val memorySearchResults: StateFlow<List<MemoryEntity>?> = _memorySearchResults.asStateFlow()

    val feedbackRules: StateFlow<List<FeedbackRuleEntity>> = repo.observeFeedbackRules()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val datasetEntries: StateFlow<List<DatasetEntryEntity>> = repo.observeDatasetEntries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val contextUsage: StateFlow<ContextUsage> = combine(
        settings,
        activeMessages,
        summaries,
    ) { st, msgs, sums ->
        ContextEngine.calculateUsage(
            systemPrompt = "system_prompt_budget",
            summaries = sums,
            activeMessages = msgs,
            maxContextTokens = 2048,
            threshold = st.compressionThreshold,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        ContextUsage(0, 0, 0, 0, 2048, 0.75f)
    )

    private val _companionState = MutableStateFlow(CompanionState())
    val companionState: StateFlow<CompanionState> = _companionState.asStateFlow()

    private var generationJob: Job? = null
    private var companionJob: Job? = null

    init {
        viewModelScope.launch {
            settingsStore.settings.collect { st ->
                if (_activeSessionId.value.isBlank()) {
                    val sid = st.activeSessionId.ifBlank {
                        repo.getOrCreateDefaultSession(st.activeProjectId, st.activeProfileId).id
                    }
                    _activeSessionId.value = sid
                    if (st.activeSessionId.isBlank()) settingsStore.setActiveSessionId(sid)
                }
            }
        }
    }

    fun clearToast() { _toastMessage.value = "" }
    fun postToast(msg: String) { _toastMessage.value = msg }

    fun selectSession(sessionId: String) {
        _activeSessionId.value = sessionId
        viewModelScope.launch { settingsStore.setActiveSessionId(sessionId) }
    }

    fun createNewSession(title: String = "Новый диалог") {
        viewModelScope.launch {
            val st = settings.value
            val session = repo.createSession(st.activeProjectId, title, st.activeProfileId, st.activeModelId)
            selectSession(session.id)
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            repo.deleteSession(sessionId)
            if (_activeSessionId.value == sessionId) {
                val st = settings.value
                val next = repo.getOrCreateDefaultSession(st.activeProjectId, st.activeProfileId)
                selectSession(next.id)
            }
        }
    }

    fun setProfile(profileId: String) {
        viewModelScope.launch {
            settingsStore.setActiveProfileId(profileId)
            _toastMessage.value = "Профиль переключён"
        }
    }

    fun setBackendMode(mode: InferenceBackendMode) {
        viewModelScope.launch { settingsStore.setBackendMode(mode) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsStore.setThemeMode(mode) }
    }

    fun setCompressionThreshold(value: Float) {
        viewModelScope.launch { settingsStore.setCompressionThreshold(value) }
    }

    fun setAutoMemorySaver(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setAutoMemorySaver(enabled) }
    }

    fun setTtsSpeed(speed: Float) {
        viewModelScope.launch { settingsStore.setTtsSpeed(speed) }
    }

    fun switchProject(projectId: String) {
        viewModelScope.launch {
            settingsStore.setActiveProjectId(projectId)
            val sess = repo.getOrCreateDefaultSession(projectId, settings.value.activeProfileId)
            selectSession(sess.id)
        }
    }

    fun createProject(name: String, description: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val proj = ProjectEntity(
                id = "proj_${UUID.randomUUID().toString().take(8)}",
                name = name.trim(),
                description = description.trim(),
            )
            repo.upsertProject(proj)
            switchProject(proj.id)
            _toastMessage.value = "Создан проект: ${proj.name}"
        }
    }

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isBlank()) return
        val sessionId = _activeSessionId.value
        if (sessionId.isBlank()) return

        generationJob?.cancel()
        generationJob = viewModelScope.launch {
            val st = settings.value

            // Direct deterministic memory commands (Запомни / Покажи память / Найди)
            if (handleLocalCommand(text, sessionId, st.activeProjectId)) return@launch

            val userMsg = ChatMessageEntity(
                id = "msg_${UUID.randomUUID().toString().take(8)}",
                sessionId = sessionId,
                role = "user",
                content = text,
                estimatedTokens = ContextEngine.estimateTokens(text),
            )
            repo.insertMessage(userMsg)

            if (st.modelRoutingEnabled) {
                val target = ModelRouter.route(text)
                _lastRoutingHint.value = "${target.label}: ${target.reason}"
            }

            // Detect user corrections via FeedbackLearningEngine
            if (feedback.isLikelyCorrection(text)) {
                val prevAssistant = activeMessages.value.lastOrNull { it.role == "assistant" }?.content.orEmpty()
                feedback.recordCorrection(
                    originalMistake = prevAssistant,
                    userCorrection = text,
                    projectId = st.activeProjectId,
                )
            }

            // Auto context compression before hitting limit (await inline so it never races generation)
            val currentActive = repo.getActiveMessages(sessionId)
            val currentSums = repo.getSummaries(sessionId)
            val mergedPrompt = repo.buildMergedSystemPrompt(st.activeProfileId, st.activeProjectId)
            val maxCtx = runtimeState.value.loadedContextSize.takeIf { it >= 512 } ?: 2048
            val usage = ContextEngine.calculateUsage(mergedPrompt, currentSums, currentActive, maxCtx, st.compressionThreshold)
            if (usage.needsCompression) {
                compressSessionInternal(sessionId = sessionId, auto = true, allowLlm = false)
            }

            // Retrieve relevant FTS5 memories for grounding
            val memHits = repo.searchMemoryFts(text.take(80)).take(4)
            val summaryBlock = repo.getSummaries(sessionId).take(1).joinToString("\n\n") {
                ContextEngine.formatSummaryForPrompt(it)
            }
            val memoryBlock = if (memHits.isNotEmpty()) {
                "[RELEVANT MEMORY]\n" + memHits.joinToString("\n") { "- (${it.category}/${it.status}) ${it.content}" }
            } else ""

            val fullSystem = listOf(mergedPrompt, summaryBlock, memoryBlock)
                .filter { it.isNotBlank() }
                .joinToString("\n\n")

            val turns = repo.getActiveMessages(sessionId).takeLast(16).map {
                ChatTurn(role = it.role, content = it.content)
            }

            _streamingText.value = ""
            val apiKey = container.secureKeyStore.getSecret(SecureKeyStore.KEY_REMOTE_SERVER_TOKEN)
            val buffer = StringBuilder()

            inference.generateStream(
                backendMode = st.backendMode,
                systemPrompt = fullSystem,
                history = turns,
                maxTokens = 640,
                externalUrl = st.externalServerUrl,
                externalModel = st.externalServerModel,
                externalApiKey = apiKey,
            ).collect { event ->
                when (event) {
                    is InferenceStreamEvent.Token -> {
                        buffer.append(event.text)
                        _streamingText.value = buffer.toString()
                    }
                    is InferenceStreamEvent.Done -> {
                        _streamingText.value = ""
                        repo.insertMessage(
                            ChatMessageEntity(
                                id = "msg_${UUID.randomUUID().toString().take(8)}",
                                sessionId = sessionId,
                                role = "assistant",
                                content = event.fullText.ifBlank { "(Пустой ответ)" },
                                estimatedTokens = ContextEngine.estimateTokens(event.fullText),
                                modelLabel = event.backendLabel,
                                tokensPerSecond = event.tokensPerSecond,
                            )
                        )
                    }
                    is InferenceStreamEvent.Cancelled -> {
                        _streamingText.value = ""
                        val partial = event.partialText.trim()
                        val textToSave = if (partial.isNotBlank()) {
                            "$partial\n\n[Остановлено пользователем]"
                        } else {
                            "[Генерация остановлена пользователем]"
                        }
                        repo.insertMessage(
                            ChatMessageEntity(
                                id = "msg_${UUID.randomUUID().toString().take(8)}",
                                sessionId = sessionId,
                                role = "assistant",
                                content = textToSave,
                                estimatedTokens = ContextEngine.estimateTokens(textToSave),
                                modelLabel = "Остановлено",
                                tokensPerSecond = event.metrics.tokensPerSecond,
                            )
                        )
                    }
                    is InferenceStreamEvent.Error -> {
                        _streamingText.value = ""
                        repo.insertMessage(
                            ChatMessageEntity(
                                id = "msg_${UUID.randomUUID().toString().take(8)}",
                                sessionId = sessionId,
                                role = "system",
                                content = event.message,
                                estimatedTokens = ContextEngine.estimateTokens(event.message),
                                modelLabel = "Статус runtime",
                            )
                        )
                    }
                }
            }
        }
    }

    private suspend fun handleLocalCommand(text: String, sessionId: String, projectId: String): Boolean {
        val lower = text.lowercase()
        when {
            lower.startsWith("запомни:") || lower.startsWith("запомни ") -> {
                val content = text.substringAfter(if (lower.startsWith("запомни:")) ":" else " ").trim()
                if (content.isNotBlank()) {
                    repo.insertMessage(ChatMessageEntity("msg_${UUID.randomUUID().toString().take(8)}", sessionId, "user", content = text, estimatedTokens = ContextEngine.estimateTokens(text)))
                    val saved = repo.remember(content, category = "long_term", source = "chat_command", projectId = projectId, status = "verified")
                    repo.insertMessage(
                        ChatMessageEntity(
                            "msg_${UUID.randomUUID().toString().take(8)}",
                            sessionId,
                            "tool",
                            content = "Сохранено в долговременную память (${saved.id}, статус verified):\n«${saved.content}»",
                            modelLabel = "Memory Engine",
                        )
                    )
                    return true
                }
            }
            lower == "покажи память" -> {
                repo.insertMessage(ChatMessageEntity("msg_${UUID.randomUUID().toString().take(8)}", sessionId, "user", content = text, estimatedTokens = ContextEngine.estimateTokens(text)))
                val items = repo.getAllMemories().filter { !it.isArchived }.take(8)
                val reply = if (items.isEmpty()) "Долговременная память пуста."
                else items.joinToString("\n") { "• [${it.category}/${it.status}] ${it.content}" }
                repo.insertMessage(ChatMessageEntity("msg_${UUID.randomUUID().toString().take(8)}", sessionId, "tool", content = reply, modelLabel = "Memory Engine"))
                return true
            }
            lower.startsWith("найди в прошлых разговорах:") || lower.startsWith("найди в памяти:") -> {
                val query = text.substringAfter(":").trim()
                repo.insertMessage(ChatMessageEntity("msg_${UUID.randomUUID().toString().take(8)}", sessionId, "user", content = text, estimatedTokens = ContextEngine.estimateTokens(text)))
                val memHits = repo.searchMemoryFts(query).take(5)
                val msgHits = repo.searchChatHistory(query).take(5)
                val reply = buildString {
                    appendLine("Результаты по запросу «$query»:")
                    if (memHits.isNotEmpty()) {
                        appendLine("Память (FTS5):")
                        memHits.forEach { appendLine("• ${it.content}") }
                    }
                    if (msgHits.isNotEmpty()) {
                        appendLine("Архив чатов:")
                        msgHits.forEach { appendLine("• [${it.role}] ${it.content.take(120)}") }
                    }
                    if (memHits.isEmpty() && msgHits.isEmpty()) append("Совпадений не найдено.")
                }
                repo.insertMessage(ChatMessageEntity("msg_${UUID.randomUUID().toString().take(8)}", sessionId, "tool", content = reply, modelLabel = "FTS5 Search"))
                return true
            }
            lower == "восстанови старый контекст" -> {
                repo.insertMessage(ChatMessageEntity("msg_${UUID.randomUUID().toString().take(8)}", sessionId, "user", content = text))
                repo.restoreArchivedMessages(sessionId)
                repo.insertMessage(ChatMessageEntity("msg_${UUID.randomUUID().toString().take(8)}", sessionId, "tool", content = "Архивные сообщения сессии восстановлены в активный контекст.", modelLabel = "Context Engine"))
                return true
            }
            lower.startsWith("вспомни из архива:") -> {
                val query = text.substringAfter(":").trim()
                repo.insertMessage(ChatMessageEntity("msg_${UUID.randomUUID().toString().take(8)}", sessionId, "user", content = text, estimatedTokens = ContextEngine.estimateTokens(text)))
                val archived = repo.getArchivedMessages(sessionId)
                val hits = ContextEngine.recallFromArchive(archived, query, limit = 5)
                val reply = if (hits.isEmpty()) {
                    "В архиве текущей сессии нет совпадений по запросу «$query»."
                } else {
                    "Найдено в архиве (${hits.size}):\n" + hits.joinToString("\n") {
                        "• [${it.role}|${it.id}] ${it.content.take(180)}"
                    }
                }
                repo.insertMessage(ChatMessageEntity("msg_${UUID.randomUUID().toString().take(8)}", sessionId, "tool", content = reply, modelLabel = "Archive Recall"))
                return true
            }
        }
        return false
    }

    fun stopGeneration() {
        inference.requestStop()
        generationJob?.cancel()
        _streamingText.value = ""
    }

    fun compressCurrentSession(auto: Boolean = false) {
        viewModelScope.launch {
            val sid = _activeSessionId.value
            if (sid.isBlank()) return@launch
            compressSessionInternal(sessionId = sid, auto = auto, allowLlm = true)
        }
    }

    private suspend fun compressSessionInternal(sessionId: String, auto: Boolean, allowLlm: Boolean) {
        val msgs = repo.getActiveMessages(sessionId)
        val prevSummary = repo.getSummaries(sessionId).firstOrNull()
        val st = settings.value
        val apiKey = container.secureKeyStore.getSecret(SecureKeyStore.KEY_REMOTE_SERVER_TOKEN)
        val canUseLlm = allowLlm && (
            (st.backendMode == InferenceBackendMode.EXTERNAL_SERVER && st.externalServerUrl.isNotBlank()) ||
                inference.hasReadyLocalModel()
            )

        val llmCaller: (suspend (String) -> Result<String>)? = if (canUseLlm && !runtimeState.value.isGenerating) {
            { prompt ->
                inference.completeOnce(
                    backendMode = st.backendMode,
                    systemPrompt = "Ты компактный архиватор контекста. Возвращай только валидный JSON.",
                    userPrompt = prompt,
                    maxTokens = 320,
                    externalUrl = st.externalServerUrl,
                    externalModel = st.externalServerModel,
                    externalApiKey = apiKey,
                ).map { it.first }
            }
        } else null

        val plan = ContextEngine.compressWithOptionalLlm(
            sessionId = sessionId,
            activeMessages = msgs,
            previousSummary = prevSummary,
            keepRecentCount = st.keepRecentMessages,
            llmSummarize = llmCaller,
        )
        if (plan == null) {
            if (!auto) _toastMessage.value = "Сжатие не требуется: мало активных сообщений."
            return
        }
        val (summary, archivedIds) = plan
        repo.insertSummary(summary)
        repo.archiveMessages(archivedIds)
        val mode = if (llmCaller != null) "LLM + проверка" else "локальный алгоритм"
        _toastMessage.value = "Контекст сжат ($mode): ${archivedIds.size} сообщ. в архив (оригиналы сохранены)."
    }

    fun restoreSessionArchive() {
        viewModelScope.launch {
            val sid = _activeSessionId.value
            if (sid.isBlank()) return@launch
            repo.restoreArchivedMessages(sid)
            _toastMessage.value = "Архивные сообщения восстановлены."
        }
    }

    // Memory actions
    fun toggleShowArchived(show: Boolean) { _showArchivedMemories.value = show }

    fun searchMemories(query: String) {
        viewModelScope.launch {
            _memorySearchResults.value = if (query.isBlank()) null
            else repo.searchMemoryFts(query, _showArchivedMemories.value)
        }
    }

    fun addMemory(content: String, category: String, status: String, source: String = "manual") {
        if (content.isBlank()) return
        viewModelScope.launch {
            repo.remember(content, category, source, settings.value.activeProjectId, 0.9f, status)
            _toastMessage.value = "Запись добавлена в память"
        }
    }

    fun updateMemory(memory: MemoryEntity) {
        viewModelScope.launch { repo.updateMemory(memory) }
    }

    fun archiveMemory(id: String) {
        viewModelScope.launch { repo.archiveMemory(id) }
    }

    fun restoreMemory(id: String) {
        viewModelScope.launch { repo.restoreMemory(id) }
    }

    fun deleteMemory(id: String) {
        viewModelScope.launch { repo.forgetMemory(id) }
    }

    fun addFeedbackRule(mistake: String, correction: String, example: String) {
        if (correction.isBlank()) return
        viewModelScope.launch {
            val rule = feedback.recordCorrection(mistake, correction, example, settings.value.activeProjectId)
            _toastMessage.value = if (rule.contradictionNote.isNotBlank()) rule.contradictionNote else "Правило сохранено"
        }
    }

    fun deleteFeedbackRule(id: String) {
        viewModelScope.launch { repo.deleteFeedbackRule(id) }
    }

    suspend fun exportDatasetJsonl(): String = repo.exportDatasetJsonl()

    // Virtual Companion (AI vs AI) with loop guards
    fun startCompanionDialogue(topic: String, roleA: String, roleB: String, maxTurns: Int) {
        if (topic.isBlank()) return
        companionJob?.cancel()
        companionJob = viewModelScope.launch {
            val st = settings.value
            val apiKey = container.secureKeyStore.getSecret(SecureKeyStore.KEY_REMOTE_SERVER_TOKEN)
            val turnsList = mutableListOf<CompanionTurn>()
            var totalTokens = 0
            val maxBudget = 2000
            val startTime = System.currentTimeMillis()
            val maxDurationMs = 90_000L

            _companionState.value = CompanionState(
                isRunning = true,
                topic = topic,
                roleA = roleA,
                roleB = roleB,
                maxTurns = maxTurns.coerceIn(2, 12),
                maxTokensBudget = maxBudget,
                statusNote = "Запуск диалога двух ролей…"
            )

            for (i in 0 until maxTurns.coerceIn(2, 12)) {
                if (System.currentTimeMillis() - startTime > maxDurationMs || totalTokens >= maxBudget) {
                    _companionState.value = _companionState.value.copy(
                        isRunning = false,
                        statusNote = "Остановлено защитой от зацикливания (время/токены)."
                    )
                    return@launch
                }

                val isA = i % 2 == 0
                val speaker = if (isA) roleA else roleB
                val sys = "Ты участник дискуссии AI vs AI. Твоя роль: $speaker. Тема: $topic. " +
                    "Отвечай кратко (3–5 предложений), не повторяй предыдущие реплики. Это симуляция двух ролей одной модели."
                val history = listOf(ChatTurn("user", if (turnsList.isEmpty()) "Начни обсуждение темы: $topic" else "Ответь оппоненту (${turnsList.last().speaker}): ${turnsList.last().content}"))

                val sb = StringBuilder()
                var errorOccurred = ""
                inference.generateStream(
                    backendMode = st.backendMode,
                    systemPrompt = sys,
                    history = history,
                    maxTokens = 220,
                    externalUrl = st.externalServerUrl,
                    externalModel = st.externalServerModel,
                    externalApiKey = apiKey,
                ).collect { ev ->
                    when (ev) {
                        is InferenceStreamEvent.Token -> sb.append(ev.text)
                        is InferenceStreamEvent.Error -> errorOccurred = ev.message
                        is InferenceStreamEvent.Cancelled -> {
                            _companionState.value = _companionState.value.copy(
                                isRunning = false,
                                statusNote = "Остановлено пользователем"
                            )
                            return@collect
                        }
                        is InferenceStreamEvent.Done -> Unit
                    }
                }
                if (!_companionState.value.isRunning) return@launch

                if (errorOccurred.isNotBlank()) {
                    _companionState.value = _companionState.value.copy(isRunning = false, statusNote = errorOccurred)
                    return@launch
                }

                val reply = sb.toString().trim()
                if (turnsList.any { it.content.equals(reply, ignoreCase = true) }) {
                    _companionState.value = _companionState.value.copy(
                        isRunning = false,
                        statusNote = "Остановлено: обнаружен повтор реплики."
                    )
                    return@launch
                }

                val toks = ContextEngine.estimateTokens(reply)
                totalTokens += toks
                turnsList.add(CompanionTurn(speaker, reply, toks))
                _companionState.value = _companionState.value.copy(
                    turns = turnsList.toList(),
                    statusNote = "Реплика ${i + 1}/$maxTurns ($totalTokens ток.)"
                )
            }

            val summary = "Итог дискуссии «$topic» ($roleA vs $roleB): ${turnsList.size} реплик, $totalTokens ток. " +
                "Заметка: обе роли генерировались одной моделью (не независимая экспертиза)."
            _companionState.value = _companionState.value.copy(
                isRunning = false,
                summary = summary,
                statusNote = "Завершено",
            )
            repo.remember(summary, category = "episodic", source = "companion", projectId = st.activeProjectId, status = "hypothesis")
        }
    }

    fun stopCompanion() {
        inference.requestStop()
        companionJob?.cancel()
        _companionState.value = _companionState.value.copy(isRunning = false, statusNote = "Остановлено пользователем")
    }

    fun saveCompanionIntervention(userNote: String) {
        if (userNote.isBlank()) return
        val current = _companionState.value.turns + CompanionTurn("Пользователь", userNote.trim(), ContextEngine.estimateTokens(userNote))
        _companionState.value = _companionState.value.copy(turns = current)
    }

    override fun onCleared() {
        super.onCleared()
        inference.requestStop()
        generationJob?.cancel()
        companionJob?.cancel()
        speech.release()
    }
}
