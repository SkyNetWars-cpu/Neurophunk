package com.example.domain.engine

import android.os.ParcelFileDescriptor
import com.example.core.InferenceBackendMode
import com.example.core.MemoryEstimator
import com.example.core.NetworkSecurityHelper
import com.example.core.ResourceMonitor
import com.example.data.db.BenchmarkResultEntity
import com.example.data.db.ModelEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.nehuatl.llamacpp.LlamaContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class ChatTurn(
    val role: String,
    val content: String,
)

data class GenerationMetrics(
    val timeToFirstTokenMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val tokensGenerated: Int = 0,
    val tokensPerSecond: Float = 0f,
    val contextLength: Int = 0,
    val modelLoadTimeMs: Long = 0L,
    val modelUnloadTimeMs: Long = 0L,
    val wasCancelled: Boolean = false,
    val errorCount: Int = 0,
    val backendLabel: String = "",
)

sealed class InferenceStreamEvent {
    data class Token(val text: String) : InferenceStreamEvent()
    data class Done(
        val fullText: String,
        val tokensPerSecond: Float,
        val backendLabel: String,
        val metrics: GenerationMetrics = GenerationMetrics(),
    ) : InferenceStreamEvent()
    data class Cancelled(val partialText: String, val metrics: GenerationMetrics) : InferenceStreamEvent()
    data class Error(val message: String, val metrics: GenerationMetrics = GenerationMetrics()) : InferenceStreamEvent()
}

data class RuntimeState(
    val isModelLoaded: Boolean = false,
    val loadedModelId: String = "",
    val loadedModelName: String = "",
    val loadedContextSize: Int = 0,
    val loadedThreads: Int = 0,
    val activeBackendLabel: String = "Нет активной модели",
    val isLoading: Boolean = false,
    val isGenerating: Boolean = false,
    val lastTokensPerSecond: Float = 0f,
    val lastTtftMs: Long = 0L,
    val lastLoadTimeMs: Long = 0L,
    val lastUnloadTimeMs: Long = 0L,
    val lastTokensCount: Int = 0,
    val totalErrors: Int = 0,
    val totalCancellations: Int = 0,
    val lastError: String = "",
    val nativeBackendAvailable: Boolean = true,
)

enum class RoutingTarget(val label: String, val reason: String) {
    DETERMINISTIC_TOOL("Локальный инструмент (код)", "Задача решается точнее детерминированным кодом"),
    WEB_ENGINE("Web Research Engine", "Требуется извлечение данных по URL или поиск"),
    BINARY_ANALYZER("Binary Format Analyzer", "Анализ HEX, энтропии или сигнатур файла"),
    SMALL_MODEL("Компактная модель", "Классификация, краткое резюме или извлечение"),
    LARGE_MODEL("Основная / серверная модель", "Сложный анализ, архитектура или код"),
}

object ModelRouter {
    fun route(prompt: String): RoutingTarget {
        val lower = prompt.lowercase()
        return when {
            lower.contains("http://") || lower.contains("https://") ->
                RoutingTarget.WEB_ENGINE
            listOf("hex", "энтроп", "сигнатур", "offset", "бинарн", ".bin", ".dat", ".bfs", "endian").any { lower.contains(it) } ->
                RoutingTarget.BINARY_ANALYZER
            listOf("sha256", "посчитай", "конверт", "найди в памяти", "покажи память").any { lower.contains(it) } ->
                RoutingTarget.DETERMINISTIC_TOOL
            prompt.length < 90 && listOf("кратко", "тег", "классифиц", "выдели").any { lower.contains(it) } ->
                RoutingTarget.SMALL_MODEL
            else ->
                RoutingTarget.LARGE_MODEL
        }
    }
}

/**
 * Pure Kotlin prompt budget trimmer so local prompts never overflow n_ctx.
 */
object PromptBudget {
    data class FittedPrompt(
        val systemPrompt: String,
        val history: List<ChatTurn>,
        val maxPredictTokens: Int,
        val wasTrimmed: Boolean,
    )

    fun fitToContext(
        systemPrompt: String,
        history: List<ChatTurn>,
        contextSize: Int,
        requestedMaxTokens: Int,
    ): FittedPrompt {
        val safeCtx = contextSize.coerceAtLeast(512)
        val safeMaxPredict = requestedMaxTokens.coerceIn(32, (safeCtx / 2).coerceAtLeast(64))
        val promptBudget = (safeCtx - safeMaxPredict - 64).coerceAtLeast(128)

        var sys = systemPrompt.trim()
        var trimmed = false

        // Keep at most 45% of prompt budget for system instructions so user turns always fit.
        val maxSysTokens = (promptBudget * 0.45f).toInt().coerceAtLeast(96)
        if (ContextEngine.estimateTokens(sys) > maxSysTokens) {
            val charCap = (maxSysTokens * 2.5f).toInt().coerceAtLeast(240)
            sys = sys.take(charCap).substringBeforeLast('\n', sys.take(charCap)).trim()
            trimmed = true
        }

        val remainingForHistory = (promptBudget - ContextEngine.estimateTokens(sys) - 16).coerceAtLeast(64)
        val kept = ArrayDeque<ChatTurn>()
        var used = 0

        for (turn in history.asReversed()) {
            val clean = turn.content.trim()
            if (clean.isEmpty()) continue
            val t = ContextEngine.estimateTokens(clean) + 6
            if (kept.isEmpty() && t > remainingForHistory) {
                val charCap = (remainingForHistory * 2.4f).toInt().coerceAtLeast(120)
                kept.addFirst(turn.copy(content = clean.takeLast(charCap)))
                trimmed = true
                break
            }
            if (used + t > remainingForHistory) {
                trimmed = true
                break
            }
            kept.addFirst(turn.copy(content = clean))
            used += t
        }

        return FittedPrompt(
            systemPrompt = sys,
            history = kept.toList(),
            maxPredictTokens = safeMaxPredict,
            wasTrimmed = trimmed,
        )
    }

    fun formatChatMlFallback(systemPrompt: String, history: List<ChatTurn>): String = buildString {
        if (systemPrompt.isNotBlank()) {
            append("<|im_start|>system\n")
            append(systemPrompt.trim())
            append("<|im_end|>\n")
        }
        history.forEach { turn ->
            val role = when (turn.role) {
                "assistant" -> "assistant"
                "system" -> "system"
                else -> "user"
            }
            append("<|im_start|>").append(role).append('\n')
            append(turn.content.trim())
            append("<|im_end|>\n")
        }
        append("<|im_start|>assistant\n")
    }
}

/**
 * Thread-safe unified inference manager wrapping:
 * 1) Real streaming on-device llama.cpp (io.github.ljcamargo:llamacpp-kotlin:0.5.3 / rnllama)
 *    with UTF-8-validated token callbacks, chunked n_batch prompt evaluation,
 *    Snapdragon 865 dotprod + arm64-v8a/x86_64 binaries, and native stopCompletion().
 * 2) Real OpenAI-compatible HTTP/SSE server (llama-server, Ollama, LM Studio, vLLM)
 *    with restricted network security (HTTPS default, LAN-only HTTP).
 *
 * Lifecycle invariants:
 * - modelMutex serializes load / unload / switch so release() never races an active native call.
 * - generationMutex is held until the native completion thread has actually exited.
 * - cancelRequested + native stopCompletion() allow immediate abort without use-after-free.
 */
class InferenceManager(
    private val resourceMonitor: ResourceMonitor? = null,
    private val httpClient: OkHttpClient = NetworkSecurityHelper.createLlmServerClient(),
) {
    private val _state = MutableStateFlow(RuntimeState())
    val state: StateFlow<RuntimeState> = _state.asStateFlow()

    private val modelMutex = Mutex()
    private val generationMutex = Mutex()

    private val loadedModelRef = AtomicReference<LlamaContext?>(null)
    private val loadedEntityRef = AtomicReference<ModelEntity?>(null)
    private val contextIdSeq = AtomicInteger(1)
    private val cancelFlag = AtomicBoolean(false)

    @Volatile
    private var activeHttpCall: okhttp3.Call? = null

    fun hasReadyLocalModel(): Boolean = (loadedModelRef.get()?.context ?: 0L) != 0L

    suspend fun loadLocalModel(
        model: ModelEntity,
        overrideThreads: Int? = null,
        bypassRamWarning: Boolean = false,
    ): Result<Long> = withContext(Dispatchers.IO) {
        modelMutex.withLock {
            val file = File(model.localPath)
            if (!file.exists()) {
                val err = "GGUF файл не найден: ${model.localPath}"
                recordError(err)
                return@withLock Result.failure(IllegalStateException(err))
            }

            val threads = (overrideThreads ?: model.threads).coerceIn(1, 8)
            val ctxSize = model.contextLength.coerceIn(512, 8192)
            val batch = model.batchSize.coerceIn(128, 1024)

            // Pre-load RAM check (weights + KV-cache + compute buffers + native overhead + Android reserve)
            if (resourceMonitor != null) {
                val snap = resourceMonitor.snapshot()
                val est = MemoryEstimator.estimate(
                    fileSizeBytes = file.length(),
                    contextLength = ctxSize,
                    batchSize = batch,
                    architecture = model.architecture,
                    availableRamBytes = snap.availableRamBytes,
                    totalRamBytes = snap.totalRamBytes,
                )
                if (est.riskLevel == "BLOCK" || (!est.isSafeToLoad && !bypassRamWarning)) {
                    recordError("Загрузка отклонена защитой RAM: ${est.explanation}")
                    return@withLock Result.failure(IllegalStateException(est.explanation))
                }
            }

            // Gracefully cancel any active generation and release previous model BEFORE loading new one
            requestStop()
            generationMutex.withLock {
                releaseLoadedLocked()
            }

            _state.value = _state.value.copy(isLoading = true, lastError = "")
            val startNs = System.nanoTime()
            try {
                val loaded = try {
                    openLlamaContext(file, ctxSize, batch, threads, useMmap = true)
                } catch (mmapErr: Throwable) {
                    if (mmapErr is OutOfMemoryError || mmapErr is UnsatisfiedLinkError) throw mmapErr
                    // Fallback for Android filesystems or models that reject mmap on FD
                    openLlamaContext(file, ctxSize, batch, threads, useMmap = false)
                }
                val loadMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                loadedModelRef.set(loaded)
                loadedEntityRef.set(model.copy(threads = threads, contextLength = ctxSize, batchSize = batch))
                _state.value = _state.value.copy(
                    isLoading = false,
                    isModelLoaded = true,
                    loadedModelId = model.id,
                    loadedModelName = model.displayName,
                    loadedContextSize = ctxSize,
                    loadedThreads = threads,
                    activeBackendLabel = "llama.cpp CPU (${threads}T • ${ctxSize}ctx)",
                    lastLoadTimeMs = loadMs,
                    lastError = "",
                    nativeBackendAvailable = true,
                )
                Result.success(loadMs)
            } catch (e: OutOfMemoryError) {
                releaseLoadedLocked()
                System.gc()
                val msg = "Недостаточно памяти (OOM) при загрузке ${model.displayName}. Уменьшите context length или выберите более лёгкую квантизацию."
                recordError(msg)
                _state.value = _state.value.copy(isLoading = false)
                Result.failure(IllegalStateException(msg, e))
            } catch (e: UnsatisfiedLinkError) {
                val msg = "Нативная библиотека llama.cpp недоступна на текущей архитектуре CPU. Подключите внешний сервер."
                _state.value = _state.value.copy(isLoading = false, nativeBackendAvailable = false)
                recordError(msg)
                Result.failure(IllegalStateException(msg, e))
            } catch (t: Throwable) {
                releaseLoadedLocked()
                val msg = NetworkSecurityHelper.redactSecrets("Ошибка загрузки модели: ${t.message ?: t::class.simpleName}")
                _state.value = _state.value.copy(isLoading = false)
                recordError(msg)
                Result.failure(IllegalStateException(msg, t))
            }
        }
    }

    private fun openLlamaContext(
        file: File,
        ctxSize: Int,
        batchSize: Int,
        threads: Int,
        useMmap: Boolean,
    ): LlamaContext {
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return try {
            val params = mapOf<String, Any>(
                "model" to file.absolutePath,
                "model_fd" to pfd.fd,
                "embedding" to false,
                "n_ctx" to ctxSize,
                "n_batch" to batchSize,
                "n_threads" to threads,
                "n_gpu_layers" to 0, // Snapdragon 865 / Adreno 650: safe CPU default
                "use_mlock" to false,
                "use_mmap" to useMmap,
                "vocab_only" to false,
            )
            // initContextWithFd() calls dup(model_fd) natively, so closing pfd in finally is safe.
            LlamaContext(contextIdSeq.getAndIncrement(), params)
        } finally {
            runCatching { pfd.close() }
        }
    }

    suspend fun unloadLocalModel(): Long = withContext(Dispatchers.IO) {
        requestStop()
        modelMutex.withLock {
            generationMutex.withLock {
                releaseLoadedLocked()
            }
        }
    }

    private fun releaseLoadedLocked(): Long {
        val handle = loadedModelRef.getAndSet(null)
        loadedEntityRef.set(null)
        val startNs = System.nanoTime()
        if (handle != null) {
            runCatching {
                if (handle.isPredicting()) handle.stopCompletion()
                handle.release()
            }
        }
        val unloadMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        _state.value = _state.value.copy(
            isModelLoaded = false,
            loadedModelId = "",
            loadedModelName = "",
            loadedContextSize = 0,
            loadedThreads = 0,
            lastUnloadTimeMs = if (handle != null) unloadMs else _state.value.lastUnloadTimeMs,
            activeBackendLabel = "Нет активной модели",
        )
        return unloadMs
    }

    fun requestStop() {
        cancelFlag.set(true)
        loadedModelRef.get()?.let { model ->
            runCatching { model.stopCompletion() }
        }
        activeHttpCall?.let { call ->
            runCatching { call.cancel() }
        }
    }

    /**
     * Generates a single complete response (used internally by ContextEngine summarization
     * and WorkerEngine LLM planning). Always runs off the main thread and obeys Mutex guards.
     */
    suspend fun completeOnce(
        backendMode: InferenceBackendMode,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = 384,
        externalUrl: String,
        externalModel: String,
        externalApiKey: String,
    ): Result<Pair<String, GenerationMetrics>> = withContext(Dispatchers.IO) {
        val sb = StringBuilder()
        var finalMetrics = GenerationMetrics()
        var errorMsg: String? = null
        var cancelled = false
        generateStream(
            backendMode = backendMode,
            systemPrompt = systemPrompt,
            history = listOf(ChatTurn("user", userPrompt)),
            maxTokens = maxTokens,
            externalUrl = externalUrl,
            externalModel = externalModel,
            externalApiKey = externalApiKey,
        ).collect { ev ->
            when (ev) {
                is InferenceStreamEvent.Token -> sb.append(ev.text)
                is InferenceStreamEvent.Done -> finalMetrics = ev.metrics
                is InferenceStreamEvent.Cancelled -> {
                    cancelled = true
                    finalMetrics = ev.metrics
                }
                is InferenceStreamEvent.Error -> {
                    errorMsg = ev.message
                    finalMetrics = ev.metrics
                }
            }
        }
        when {
            errorMsg != null -> Result.failure(IllegalStateException(errorMsg))
            cancelled -> Result.failure(CancellationException("Генерация отменена"))
            else -> Result.success(sb.toString().trim() to finalMetrics)
        }
    }

    /**
     * Real token-by-token streaming Flow directly from llama.cpp JNI callback or OpenAI SSE.
     * Serialized via generationMutex so concurrent requests never corrupt native context.
     */
    fun generateStream(
        backendMode: InferenceBackendMode,
        systemPrompt: String,
        history: List<ChatTurn>,
        maxTokens: Int = 512,
        externalUrl: String,
        externalModel: String,
        externalApiKey: String,
    ): Flow<InferenceStreamEvent> = flow {
        if (!generationMutex.tryLock()) {
            emit(InferenceStreamEvent.Error("Предыдущая генерация ещё завершается. Подождите или нажмите «Стоп»."))
            return@flow
        }

        cancelFlag.set(false)
        _state.value = _state.value.copy(isGenerating = true, lastError = "")

        val useLocal = when (backendMode) {
            InferenceBackendMode.LOCAL_GGUF -> true
            InferenceBackendMode.EXTERNAL_SERVER -> false
            InferenceBackendMode.AUTO -> (loadedModelRef.get()?.context ?: 0L) != 0L
        }

        val startNs = System.nanoTime()
        var firstTokenNs = 0L
        var tokenCount = 0
        val buffer = StringBuilder()

        try {
            if (useLocal) {
                val handle = loadedModelRef.get()
                val entity = loadedEntityRef.get()
                if (handle == null || entity == null || handle.context == 0L) {
                    val err = "Локальная GGUF-модель не загружена. Откройте вкладку «Модели», установите/импортируйте GGUF и нажмите «Загрузить», либо выберите внешний сервер."
                    recordError(err)
                    emit(InferenceStreamEvent.Error(err))
                    return@flow
                }

                val fitted = PromptBudget.fitToContext(
                    systemPrompt = systemPrompt,
                    history = history,
                    contextSize = entity.contextLength,
                    requestedMaxTokens = maxTokens,
                )
                val prompt = formatLocalChatPrompt(handle, fitted.systemPrompt, fitted.history)
                val completionParams = mapOf<String, Any>(
                    "prompt" to prompt,
                    "temperature" to entity.temperature.coerceIn(0f, 2f).toDouble(),
                    "top_p" to entity.topP.coerceIn(0.05f, 1f).toDouble(),
                    "top_k" to entity.topK.coerceIn(1, 200),
                    "min_p" to 0.05,
                    "penalty_repeat" to entity.repeatPenalty.coerceIn(1f, 2f).toDouble(),
                    "penalty_last_n" to 64,
                    "n_threads" to entity.threads.coerceIn(1, 8),
                    "n_predict" to fitted.maxPredictTokens,
                    "emit_partial_completion" to true,
                    "ignore_eos" to false,
                    "stop" to LOCAL_STOP_SEQUENCES,
                )

                val tokenChannel = Channel<String>(capacity = Channel.UNLIMITED)
                val completionResult = CompletableDeferred<Result<Map<String, Any>>>()

                try {
                    coroutineScope {
                        val nativeJob = launch(Dispatchers.IO) {
                            val res = runCatching {
                                handle.setTokenCallback { piece ->
                                    if (cancelFlag.get()) {
                                        runCatching { handle.stopCompletion() }
                                    } else if (piece.isNotEmpty()) {
                                        tokenChannel.trySend(piece)
                                    }
                                }
                                handle.completion(completionParams)
                            }
                            tokenChannel.close()
                            completionResult.complete(res)
                        }
                        try {
                            for (chunk in tokenChannel) {
                                if (cancelFlag.get()) {
                                    runCatching { handle.stopCompletion() }
                                    throw CancellationException("Остановлено пользователем")
                                }
                                if (firstTokenNs == 0L) firstTokenNs = System.nanoTime()
                                tokenCount++
                                buffer.append(chunk)
                                emit(InferenceStreamEvent.Token(chunk))
                            }
                            val res = completionResult.await()
                            res.onSuccess { map ->
                                if (buffer.isEmpty()) {
                                    val fallbackText = (map["text"] as? String).orEmpty()
                                    if (fallbackText.isNotEmpty() && !cancelFlag.get()) {
                                        firstTokenNs = System.nanoTime()
                                        tokenCount = ContextEngine.estimateTokens(fallbackText)
                                        buffer.append(fallbackText)
                                        emit(InferenceStreamEvent.Token(fallbackText))
                                    }
                                }
                            }.onFailure { err ->
                                if (!cancelFlag.get()) throw err
                            }
                        } finally {
                            if (nativeJob.isActive) {
                                cancelFlag.set(true)
                                runCatching { handle.stopCompletion() }
                                withContext(NonCancellable) { nativeJob.join() }
                            }
                        }
                    }

                    if (cancelFlag.get()) {
                        val metrics = buildCancelledMetrics(startNs, firstTokenNs, tokenCount, buffer.toString(), entity.contextLength, "llama.cpp")
                        _state.value = _state.value.copy(totalCancellations = _state.value.totalCancellations + 1)
                        emit(InferenceStreamEvent.Cancelled(buffer.toString(), metrics))
                        return@flow
                    }

                    val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                    val ttftMs = if (firstTokenNs > 0L) ((firstTokenNs - startNs) / 1_000_000L).coerceAtLeast(0L) else totalMs
                    val estTokens = maxOf(tokenCount, ContextEngine.estimateTokens(buffer.toString()))
                    val tps = estTokens / (totalMs / 1000f).coerceAtLeast(0.05f)
                    val metrics = GenerationMetrics(
                        timeToFirstTokenMs = ttftMs,
                        totalDurationMs = totalMs,
                        tokensGenerated = estTokens,
                        tokensPerSecond = tps,
                        contextLength = entity.contextLength,
                        modelLoadTimeMs = _state.value.lastLoadTimeMs,
                        modelUnloadTimeMs = _state.value.lastUnloadTimeMs,
                        backendLabel = "llama.cpp CPU (${entity.threads}T)",
                    )
                    _state.value = _state.value.copy(
                        lastTokensPerSecond = tps,
                        lastTtftMs = ttftMs,
                        lastTokensCount = estTokens,
                    )
                    emit(InferenceStreamEvent.Done(buffer.toString(), tps, "llama.cpp • ${entity.displayName}", metrics))
                } catch (_: CancellationException) {
                    val metrics = buildCancelledMetrics(startNs, firstTokenNs, tokenCount, buffer.toString(), entity.contextLength, "llama.cpp")
                    _state.value = _state.value.copy(totalCancellations = _state.value.totalCancellations + 1)
                    emit(InferenceStreamEvent.Cancelled(buffer.toString(), metrics))
                } catch (e: OutOfMemoryError) {
                    releaseLoadedLocked()
                    System.gc()
                    val err = "Нехватка RAM (OOM) во время генерации. Модель выгружена для защиты системы."
                    recordError(err)
                    emit(InferenceStreamEvent.Error(err))
                }
            } else {
                val validatedUrl = NetworkSecurityHelper.validateLlmServerUrl(externalUrl)
                if (validatedUrl.isFailure) {
                    val err = validatedUrl.exceptionOrNull()?.message ?: "Некорректный URL сервера."
                    recordError(err)
                    emit(InferenceStreamEvent.Error(err))
                    return@flow
                }

                streamFromOpenAiServer(
                    baseUrl = validatedUrl.getOrThrow(),
                    model = externalModel.ifBlank { "local-model" },
                    apiKey = externalApiKey,
                    systemPrompt = systemPrompt,
                    history = history,
                    maxTokens = maxTokens,
                    startNs = startNs,
                    onToken = { chunk ->
                        if (firstTokenNs == 0L) firstTokenNs = System.nanoTime()
                        tokenCount++
                        buffer.append(chunk)
                        emit(InferenceStreamEvent.Token(chunk))
                    },
                    onDone = { full, tps, ttftMs, totalMs ->
                        val estTokens = maxOf(tokenCount, ContextEngine.estimateTokens(full))
                        val metrics = GenerationMetrics(
                            timeToFirstTokenMs = ttftMs,
                            totalDurationMs = totalMs,
                            tokensGenerated = estTokens,
                            tokensPerSecond = tps,
                            contextLength = 0,
                            backendLabel = "Сервер • $externalModel",
                        )
                        _state.value = _state.value.copy(
                            lastTokensPerSecond = tps,
                            lastTtftMs = ttftMs,
                            lastTokensCount = estTokens,
                            activeBackendLabel = "Сервер • $externalModel",
                        )
                        emit(InferenceStreamEvent.Done(full, tps, "Сервер • $externalModel", metrics))
                    },
                    onCancelled = {
                        val metrics = buildCancelledMetrics(startNs, firstTokenNs, tokenCount, buffer.toString(), 0, "Сервер")
                        _state.value = _state.value.copy(totalCancellations = _state.value.totalCancellations + 1)
                        emit(InferenceStreamEvent.Cancelled(buffer.toString(), metrics))
                    },
                    onError = { msg ->
                        recordError(msg)
                        emit(InferenceStreamEvent.Error(msg))
                    }
                )
            }
        } catch (_: CancellationException) {
            val metrics = buildCancelledMetrics(startNs, firstTokenNs, tokenCount, buffer.toString(), 0, "runtime")
            emit(InferenceStreamEvent.Cancelled(buffer.toString(), metrics))
        } catch (t: Throwable) {
            val msg = NetworkSecurityHelper.redactSecrets("Сбой генерации: ${t.message ?: t::class.simpleName}")
            recordError(msg)
            emit(InferenceStreamEvent.Error(msg))
        } finally {
            activeHttpCall = null
            _state.value = _state.value.copy(isGenerating = false)
            generationMutex.unlock()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Repeatable benchmark comparing 4, 6, and 8 CPU threads on the same model and prompt.
     */
    suspend fun runThreadBenchmark(
        model: ModelEntity,
        prompt: String = "Кратко перечисли 3 преимущества локальных языковых моделей на Android.",
        threadCounts: List<Int> = listOf(4, 6, 8),
        maxTokens: Int = 96,
        onProgress: (String) -> Unit = {},
    ): List<BenchmarkResultEntity> = withContext(Dispatchers.IO) {
        val results = mutableListOf<BenchmarkResultEntity>()
        for (threads in threadCounts) {
            onProgress("Тест $threads потоков: загрузка модели…")
            val loadRes = loadLocalModel(model, overrideThreads = threads, bypassRamWarning = false)
            if (loadRes.isFailure) {
                results.add(
                    BenchmarkResultEntity(
                        id = "bm_${UUID.randomUUID().toString().take(8)}",
                        modelId = model.id,
                        modelName = model.displayName,
                        threads = threads,
                        contextLength = model.contextLength,
                        loadTimeMs = 0L,
                        ttftMs = 0L,
                        totalTimeMs = 0L,
                        tokensGenerated = 0,
                        tokensPerSecond = 0f,
                        promptPreview = prompt.take(80),
                        errorMessage = loadRes.exceptionOrNull()?.message ?: "Ошибка загрузки",
                    )
                )
                continue
            }
            val loadMs = loadRes.getOrDefault(0L)
            onProgress("Тест $threads потоков: генерация…")
            val genRes = completeOnce(
                backendMode = InferenceBackendMode.LOCAL_GGUF,
                systemPrompt = "Отвечай кратко и по делу.",
                userPrompt = prompt,
                maxTokens = maxTokens,
                externalUrl = "",
                externalModel = "",
                externalApiKey = "",
            )
            val m = genRes.getOrNull()?.second
            val err = genRes.exceptionOrNull()?.message.orEmpty()
            val unloadMs = unloadLocalModel()
            results.add(
                BenchmarkResultEntity(
                    id = "bm_${UUID.randomUUID().toString().take(8)}",
                    modelId = model.id,
                    modelName = model.displayName,
                    threads = threads,
                    contextLength = model.contextLength,
                    loadTimeMs = loadMs,
                    unloadTimeMs = unloadMs,
                    ttftMs = m?.timeToFirstTokenMs ?: 0L,
                    totalTimeMs = m?.totalDurationMs ?: 0L,
                    tokensGenerated = m?.tokensGenerated ?: 0,
                    tokensPerSecond = m?.tokensPerSecond ?: 0f,
                    promptPreview = prompt.take(80),
                    errorMessage = err,
                )
            )
        }
        onProgress("Бенчмарк завершён (${results.size} прогонов)")
        results
    }

    private suspend fun streamFromOpenAiServer(
        baseUrl: String,
        model: String,
        apiKey: String,
        systemPrompt: String,
        history: List<ChatTurn>,
        maxTokens: Int,
        startNs: Long,
        onToken: suspend (String) -> Unit,
        onDone: suspend (String, Float, Long, Long) -> Unit,
        onCancelled: suspend () -> Unit,
        onError: suspend (String) -> Unit,
    ) {
        val messages = JSONArray()
        if (systemPrompt.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        history.forEach { turn ->
            val mappedRole = when (turn.role) {
                "assistant" -> "assistant"
                "system" -> "system"
                else -> "user"
            }
            messages.put(JSONObject().put("role", mappedRole).put("content", turn.content))
        }

        val payload = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("max_tokens", maxTokens)
            .put("stream", true)

        val endpoint = if (baseUrl.endsWith("/v1")) "$baseUrl/chat/completions" else "$baseUrl/v1/chat/completions"
        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Accept", "text/event-stream")
        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }

        val call = httpClient.newCall(reqBuilder.build())
        activeHttpCall = call
        val sb = StringBuilder()
        var firstNs = 0L

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    onError("Сервер ответил HTTP ${response.code}: ${response.message}. Проверьте URL и запущен ли llama-server/Ollama.")
                    return
                }
                val body = response.body ?: run {
                    onError("Пустой ответ от сервера.")
                    return
                }
                val reader = BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8))
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    if (cancelFlag.get()) {
                        onCancelled()
                        return
                    }
                    val raw = line?.trim().orEmpty()
                    if (!raw.startsWith("data:")) continue
                    val data = raw.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    runCatching {
                        val json = JSONObject(data)
                        val choices = json.optJSONArray("choices") ?: return@runCatching
                        if (choices.length() == 0) return@runCatching
                        val delta = choices.getJSONObject(0).optJSONObject("delta")
                        val content = delta?.optString("content", "") ?: ""
                        if (content.isNotEmpty()) {
                            if (firstNs == 0L) firstNs = System.nanoTime()
                            sb.append(content)
                            onToken(content)
                        }
                    }
                }
            }
        } catch (e: java.io.IOException) {
            if (cancelFlag.get()) {
                onCancelled()
                return
            }
            onError(NetworkSecurityHelper.redactSecrets("Сетевая ошибка сервера: ${e.message}"))
            return
        }

        val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        val ttftMs = if (firstNs > 0L) ((firstNs - startNs) / 1_000_000L).coerceAtLeast(0L) else totalMs
        val fullText = sb.toString()
        val tps = ContextEngine.estimateTokens(fullText) / (totalMs / 1000f).coerceAtLeast(0.05f)
        onDone(fullText, tps, ttftMs, totalMs)
    }

    suspend fun testExternalServer(baseUrl: String, apiKey: String): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = NetworkSecurityHelper.validateLlmServerUrl(baseUrl).getOrThrow()
            val endpoint = if (clean.endsWith("/v1")) "$clean/models" else "$clean/v1/models"
            val builder = Request.Builder().url(endpoint).get()
            if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")
            httpClient.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}: ${resp.message}")
                val text = resp.body?.string().orEmpty().take(512_000)
                val arr = JSONObject(text).optJSONArray("data") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        val id = arr.getJSONObject(i).optString("id")
                        if (id.isNotBlank()) add(id)
                    }
                }
            }
        }
    }

    private fun buildCancelledMetrics(
        startNs: Long,
        firstTokenNs: Long,
        tokenCount: Int,
        partial: String,
        ctxSize: Int,
        backend: String,
    ): GenerationMetrics {
        val totalMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        val ttftMs = if (firstTokenNs > 0L) ((firstTokenNs - startNs) / 1_000_000L).coerceAtLeast(0L) else totalMs
        val est = maxOf(tokenCount, ContextEngine.estimateTokens(partial))
        return GenerationMetrics(
            timeToFirstTokenMs = ttftMs,
            totalDurationMs = totalMs,
            tokensGenerated = est,
            tokensPerSecond = est / (totalMs / 1000f).coerceAtLeast(0.05f),
            contextLength = ctxSize,
            wasCancelled = true,
            backendLabel = backend,
        )
    }

    private fun recordError(msg: String) {
        val clean = NetworkSecurityHelper.redactSecrets(msg)
        _state.value = _state.value.copy(
            lastError = clean,
            totalErrors = _state.value.totalErrors + 1,
        )
    }

    private fun formatLocalChatPrompt(
        context: LlamaContext,
        systemPrompt: String,
        history: List<ChatTurn>,
    ): String {
        val messages = buildList<Map<String, Any>> {
            if (systemPrompt.isNotBlank()) {
                add(mapOf("role" to "system", "content" to systemPrompt.trim()))
            }
            history.forEach { turn ->
                val role = when (turn.role) {
                    "assistant" -> "assistant"
                    "system" -> "system"
                    else -> "user"
                }
                add(mapOf("role" to role, "content" to turn.content.trim()))
            }
        }
        val formatted = runCatching { context.getFormattedChat(messages, "") }.getOrNull()
        return if (!formatted.isNullOrBlank()) {
            formatted
        } else {
            PromptBudget.formatChatMlFallback(systemPrompt, history)
        }
    }

    companion object {
        private val LOCAL_STOP_SEQUENCES = listOf(
            "<|im_end|>",
            "<|eot_id|>",
            "<end_of_turn>",
            "</s>",
            "<|end|>",
            "<|user|>",
            "<|system|>",
        )
    }
}
