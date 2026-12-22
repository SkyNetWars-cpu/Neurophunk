package com.example.domain.engine

import android.content.Context
import android.os.StatFs
import com.example.core.NetworkSecurityHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class HfModelCandidate(
    val repoId: String,
    val downloads: Long,
    val likes: Int,
    val ggufFiles: List<HfGgufFile> = emptyList(),
)

data class HfGgufFile(
    val fileName: String,
    val sizeBytes: Long,
    val downloadUrl: String,
    val sha256: String = "",
)

data class DownloadProgress(
    val isActive: Boolean = false,
    val fileName: String = "",
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val statusText: String = "",
    val error: String = "",
) {
    val fraction: Float
        get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

data class RecommendedModelPreset(
    val id: String,
    val title: String,
    val paramsLabel: String,
    val sizeLabel: String,
    val approxSizeBytes: Long,
    val description: String,
    val repoId: String,
    val defaultFileName: String,
) {
    val repoUrl: String get() = "https://huggingface.co/$repoId"
    val directDownloadUrl: String get() = "https://huggingface.co/$repoId/resolve/main/$defaultFileName"
}

val RECOMMENDED_3B_MODELS: List<RecommendedModelPreset> = listOf(
    RecommendedModelPreset(
        id = "qwen25_3b_official",
        title = "Qwen2.5 3B Instruct",
        paramsLabel = "3B • Q4_K_M",
        sizeLabel = "~1.93 ГБ",
        approxSizeBytes = 2_070_000_000L,
        description = "Отлично работает с русским языком, логикой и задачами ассистента.",
        repoId = "Qwen/Qwen2.5-3B-Instruct-GGUF",
        defaultFileName = "qwen2.5-3b-instruct-q4_k_m.gguf",
    ),
    RecommendedModelPreset(
        id = "qwen25_3b_bartowski",
        title = "Qwen2.5 3B Instruct (imatrix)",
        paramsLabel = "3B • Q4_K_M",
        sizeLabel = "~1.93 ГБ",
        approxSizeBytes = 2_070_000_000L,
        description = "Калиброванная imatrix-квантизация от bartowski (улучшенное качество на Q4).",
        repoId = "bartowski/Qwen2.5-3B-Instruct-GGUF",
        defaultFileName = "Qwen2.5-3B-Instruct-Q4_K_M.gguf",
    ),
    RecommendedModelPreset(
        id = "llama32_3b_bartowski",
        title = "Llama 3.2 3B Instruct",
        paramsLabel = "3B • Q4_K_M",
        sizeLabel = "~2.02 ГБ",
        approxSizeBytes = 2_170_000_000L,
        description = "Быстрая универсальная модель Meta (imatrix-версия bartowski).",
        repoId = "bartowski/Llama-3.2-3B-Instruct-GGUF",
        defaultFileName = "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
    ),
    RecommendedModelPreset(
        id = "llama32_3b_unsloth",
        title = "Llama 3.2 3B Instruct (Unsloth)",
        paramsLabel = "3B • Q4_K_M",
        sizeLabel = "~2.02 ГБ",
        approxSizeBytes = 2_170_000_000L,
        description = "Альтернативная сборка Llama 3.2 3B от Unsloth.",
        repoId = "unsloth/Llama-3.2-3B-Instruct-GGUF",
        defaultFileName = "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
    ),
    RecommendedModelPreset(
        id = "qwen25_coder_3b",
        title = "Qwen2.5 Coder 3B Instruct",
        paramsLabel = "3B • Q4_K_M",
        sizeLabel = "~1.93 ГБ",
        approxSizeBytes = 2_070_000_000L,
        description = "Специализирована на коде (Kotlin, C++, Python, скрипты).",
        repoId = "Qwen/Qwen2.5-Coder-3B-Instruct-GGUF",
        defaultFileName = "qwen2.5-coder-3b-instruct-q4_k_m.gguf",
    ),
    RecommendedModelPreset(
        id = "phi35_mini",
        title = "Phi-3.5 mini Instruct",
        paramsLabel = "3.8B • Q4_K_M",
        sizeLabel = "~2.39 ГБ",
        approxSizeBytes = 2_570_000_000L,
        description = "Модель для рассуждений (чуть тяжелее по RAM — лучше при 8+ ГБ или ctx 1024).",
        repoId = "bartowski/Phi-3.5-mini-instruct-GGUF",
        defaultFileName = "Phi-3.5-mini-instruct-Q4_K_M.gguf",
    ),
)

/**
 * Real Hugging Face Hub API search and resumable HTTP Range downloader
 * with free-space check and SHA-256 verification.
 */
class ModelDownloadManager(
    private val context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor { chain ->
            var request = chain.request()
            var response = chain.proceed(request)
            var hops = 0
            while (response.isRedirect && hops < NetworkSecurityHelper.MAX_REDIRECTS) {
                val location = response.header("Location") ?: break
                val nextUrl = request.url.resolve(location) ?: break
                if (nextUrl.scheme != "https") {
                    response.close()
                    throw java.io.IOException("Редирект загрузки отклонён: требуется HTTPS.")
                }
                response.close()
                hops++
                request = request.newBuilder().url(nextUrl).build()
                response = chain.proceed(request)
            }
            if (response.isRedirect && hops >= NetworkSecurityHelper.MAX_REDIRECTS) {
                response.close()
                throw java.io.IOException("Превышен лимит перенаправлений при загрузке модели.")
            }
            response
        }
        .build()
) {
    private val _progress = MutableStateFlow(DownloadProgress())
    val progress: StateFlow<DownloadProgress> = _progress.asStateFlow()

    @Volatile
    private var cancelled = false

    val modelsDir: File
        get() = File(context.filesDir, "models").apply { mkdirs() }

    fun cancelCurrent() {
        cancelled = true
    }

    suspend fun searchHuggingFace(query: String): Result<List<HfModelCandidate>> = withContext(Dispatchers.IO) {
        runCatching {
            val encoded = URLEncoder.encode(query.ifBlank { "gguf" }, "UTF-8")
            val url = "https://huggingface.co/api/models?search=$encoded&filter=gguf&sort=downloads&direction=-1&limit=15"
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Hugging Face API HTTP ${resp.code}")
                val arr = JSONArray(resp.body?.string().orEmpty())
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val id = o.optString("id")
                        if (id.isNotBlank()) {
                            add(
                                HfModelCandidate(
                                    repoId = id,
                                    downloads = o.optLong("downloads", 0L),
                                    likes = o.optInt("likes", 0),
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    suspend fun listRepoGgufFiles(repoId: String): Result<List<HfGgufFile>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://huggingface.co/api/models/$repoId/tree/main"
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code} при чтении файлов $repoId")
                val arr = JSONArray(resp.body?.string().orEmpty())
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val path = o.optString("path")
                        if (path.endsWith(".gguf", ignoreCase = true)) {
                            val lfs = o.optJSONObject("lfs")
                            val size = lfs?.optLong("size") ?: o.optLong("size", 0L)
                            val oid = lfs?.optString("oid", "") ?: ""
                            add(
                                HfGgufFile(
                                    fileName = path,
                                    sizeBytes = size,
                                    downloadUrl = "https://huggingface.co/$repoId/resolve/main/$path",
                                    sha256 = oid,
                                )
                            )
                        }
                    }
                }.sortedBy { it.sizeBytes }
            }
        }
    }

    /**
     * Downloads a GGUF file with HTTP Range resume support and disk-space verification.
     */
    suspend fun downloadResumable(
        url: String,
        fileName: String,
        expectedSize: Long,
        expectedSha256: String = "",
    ): Result<File> = withContext(Dispatchers.IO) {
        cancelled = false
        val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val target = File(modelsDir, safeName)
        val partFile = File(modelsDir, "$safeName.part")

        val availSpace = runCatching { StatFs(modelsDir.absolutePath).availableBytes }.getOrDefault(0L)
        if (expectedSize > 0 && availSpace > 0 && expectedSize + (128L * 1024 * 1024) > availSpace) {
            val msg = "Недостаточно места: нужно ~${expectedSize / (1024 * 1024)} МБ + запас."
            _progress.value = DownloadProgress(error = msg)
            return@withContext Result.failure(IllegalStateException(msg))
        }

        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        _progress.value = DownloadProgress(
            isActive = true,
            fileName = safeName,
            downloadedBytes = existingBytes,
            totalBytes = expectedSize,
            statusText = if (existingBytes > 0) "Продолжение загрузки…" else "Подключение…",
        )

        return@withContext runCatching {
            require(url.trim().startsWith("https://", ignoreCase = true)) {
                "Загрузка моделей разрешена только по защищённому протоколу HTTPS."
            }
            val reqBuilder = Request.Builder().url(url).get()
            if (existingBytes > 0) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    error("Ошибка загрузки HTTP ${resp.code}: ${resp.message}")
                }
                val isResume = resp.code == 206
                val startOffset = if (isResume) existingBytes else 0L
                val body = resp.body ?: error("Пустое тело ответа")
                val total = if (isResume) {
                    startOffset + body.contentLength().coerceAtLeast(0L)
                } else {
                    body.contentLength().takeIf { it > 0 } ?: expectedSize
                }

                RandomAccessFile(partFile, "rw").use { raf ->
                    if (isResume) raf.seek(startOffset) else raf.setLength(0L)
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = startOffset
                    var windowBytes = 0L
                    var windowStart = System.currentTimeMillis()
                    var currentSpeed = 0L

                    body.byteStream().use { input ->
                        while (true) {
                            if (cancelled) {
                                _progress.value = _progress.value.copy(
                                    isActive = false,
                                    statusText = "Загрузка приостановлена (можно продолжить)"
                                )
                                error("Загрузка приостановлена")
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            raf.write(buffer, 0, read)
                            downloaded += read
                            windowBytes += read
                            val now = System.currentTimeMillis()
                            if (now - windowStart >= 400) {
                                currentSpeed = (windowBytes * 1000L) / (now - windowStart).coerceAtLeast(1L)
                                windowBytes = 0L
                                windowStart = now
                                _progress.value = DownloadProgress(
                                    isActive = true,
                                    fileName = safeName,
                                    downloadedBytes = downloaded,
                                    totalBytes = total,
                                    speedBytesPerSec = currentSpeed,
                                    statusText = "Загрузка…",
                                )
                            }
                        }
                    }
                }
            }

            if (target.exists()) target.delete()
            if (!partFile.renameTo(target)) {
                partFile.copyTo(target, overwrite = true)
                partFile.delete()
            }

            if (expectedSha256.isNotBlank()) {
                _progress.value = _progress.value.copy(statusText = "Проверка SHA-256…")
                val actual = computeFileSha256(target)
                if (!actual.equals(expectedSha256, ignoreCase = true)) {
                    error("SHA-256 не совпал! Ожидался ${expectedSha256.take(12)}…, получен ${actual.take(12)}…")
                }
            }

            _progress.value = DownloadProgress(
                isActive = false,
                fileName = safeName,
                downloadedBytes = target.length(),
                totalBytes = target.length(),
                statusText = "Готово",
            )
            target
        }.onFailure { e ->
            if (!cancelled) {
                _progress.value = _progress.value.copy(
                    isActive = false,
                    error = NetworkSecurityHelper.redactSecrets(e.message ?: "Ошибка загрузки"),
                )
            }
        }
    }

    suspend fun computeFileSha256(file: File): String = withContext(Dispatchers.IO) {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            var n: Int
            while (input.read(buf).also { n = it } != -1) {
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }
}
