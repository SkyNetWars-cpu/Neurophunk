package com.example.domain.engine

import com.example.core.NetworkSecurityHelper
import com.example.data.db.ResearchSourceEntity
import com.example.data.db.ResearchTaskEntity
import com.example.data.repository.WorkstationRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ResearchRunState(
    val isRunning: Boolean = false,
    val activeTaskId: String = "",
    val currentUrl: String = "",
    val processed: Int = 0,
    val maxPages: Int = 5,
    val statusNote: String = "",
)

/**
 * Legal, documented Web Research engine using OkHttp + Jsoup.
 * Extracts text, headings, code blocks, tables, and links with SHA-256 deduplication.
 * Does NOT attempt to bypass CAPTCHAs or site protections.
 */
class WebResearchEngine(
    private val repository: WorkstationRepository,
    private val httpClient: OkHttpClient = NetworkSecurityHelper.createSafeResearchClient(),
) {
    private val _runState = MutableStateFlow(ResearchRunState())
    val runState: StateFlow<ResearchRunState> = _runState.asStateFlow()

    @Volatile
    private var stopRequested = false

    fun stop() {
        stopRequested = true
    }

    suspend fun fetchAndStorePage(
        url: String,
        projectId: String,
        taskId: String = "",
        maxBytes: Int = 2 * 1024 * 1024,
    ): Result<Pair<ResearchSourceEntity, List<String>>> = withContext(Dispatchers.IO) {
        runCatching {
            val canonical = NetworkSecurityHelper.validatePublicResearchUrl(url, resolveDns = true).getOrThrow()
            val existing = repository.findSourceByUrl(canonical)
            if (existing != null) {
                return@runCatching existing to emptyList()
            }

            val req = Request.Builder()
                .url(canonical)
                .header("User-Agent", "NexusLocalResearch/1.0 (+Android Local Workstation)")
                .get()
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}: ${resp.message}")
                val contentType = resp.header("Content-Type").orEmpty()
                val body = resp.body ?: error("Пустой ответ сервера")
                val len = body.contentLength()
                if (len > maxBytes) error("Файл слишком большой (${len / 1024} КБ > ${maxBytes / 1024} КБ)")

                val rawBytes = body.byteStream().use { it.readBytesBounded(maxBytes) }
                val sha = WorkstationRepository.sha256Hex(rawBytes.decodeToString())

                if (contentType.contains("pdf", ignoreCase = true) || canonical.endsWith(".pdf", true)) {
                    val src = ResearchSourceEntity(
                        id = "src_${UUID.randomUUID().toString().take(8)}",
                        taskId = taskId,
                        projectId = projectId,
                        canonicalUrl = canonical,
                        title = canonical.substringAfterLast('/').ifBlank { "PDF документ" },
                        excerpt = "PDF-файл (${rawBytes.size / 1024} КБ). Для глубокого разбора сохраните документ и откройте в Document Lab.",
                        fullText = "PDF обнаружен по URL: $canonical (${rawBytes.size} байт)",
                        contentType = "application/pdf",
                        contentHashSha256 = sha,
                    )
                    repository.upsertResearchSource(src)
                    return@runCatching src to emptyList()
                }

                val html = rawBytes.toString(Charsets.UTF_8)
                val doc = Jsoup.parse(html, canonical)
                doc.select("script, style, nav, footer, noscript, iframe, svg").remove()

                val title = doc.title().ifBlank { canonical }
                val codeBlocks = JSONArray()
                doc.select("pre, code").take(12).forEach { el ->
                    val txt = el.text().trim()
                    if (txt.length >= 20) codeBlocks.put(txt.take(1500))
                }

                val tables = JSONArray()
                doc.select("table").take(6).forEach { tbl ->
                    val rows = tbl.select("tr").take(10).joinToString("\n") { tr ->
                        tr.select("th, td").joinToString(" | ") { it.text().trim() }
                    }
                    if (rows.isNotBlank()) tables.put(rows.take(1200))
                }

                val extractedText = buildString {
                    doc.select("h1, h2, h3, p, li").forEach { el ->
                        val t = el.text().trim()
                        if (t.length >= 12) {
                            if (el.tagName().startsWith("h")) appendLine("## $t") else appendLine(t)
                        }
                    }
                }.trim().ifBlank { doc.body().text().trim() }

                val outLinks = doc.select("a[href]")
                    .mapNotNull { el ->
                        val abs = el.absUrl("href")
                        if (abs.startsWith("http://") || abs.startsWith("https://")) {
                            NetworkSecurityHelper.validatePublicResearchUrl(abs, resolveDns = false).getOrNull()
                        } else null
                    }
                    .distinct()
                    .take(25)

                val excerpt = extractedText.take(420)
                val source = ResearchSourceEntity(
                    id = "src_${UUID.randomUUID().toString().take(8)}",
                    taskId = taskId,
                    projectId = projectId,
                    canonicalUrl = canonical,
                    title = title.take(200),
                    excerpt = excerpt,
                    fullText = extractedText.take(30_000),
                    codeBlocksJson = codeBlocks.toString(),
                    tablesJson = tables.toString(),
                    linksCount = outLinks.size,
                    contentType = contentType.substringBefore(';').ifBlank { "text/html" },
                    contentHashSha256 = sha,
                )
                repository.upsertResearchSource(source)

                // Store concise verified reference in technical memory
                repository.remember(
                    content = "[$title] ${excerpt.take(260)}",
                    category = "technical",
                    source = canonical,
                    projectId = projectId,
                    confidence = 0.75f,
                    status = "pending_review",
                    evidenceRefs = "sha256:${sha.take(12)}",
                )

                source to outLinks
            }
        }.recoverCatching { e ->
            throw IllegalStateException(NetworkSecurityHelper.redactSecrets(e.message ?: "Ошибка загрузки страницы"), e)
        }
    }

    /**
     * Silent Research BFS queue with max depth, page limit, domain filter, and rate limiting.
     */
    suspend fun runSilentResearch(
        task: ResearchTaskEntity,
        seedUrls: List<String>,
        delayMs: Long = 1200L,
    ) = withContext(Dispatchers.IO) {
        stopRequested = false
        val queue = ArrayDeque<Pair<String, Int>>()
        val visited = mutableSetOf<String>()
        seedUrls.forEach { url ->
            NetworkSecurityHelper.validatePublicResearchUrl(url, resolveDns = false).getOrNull()?.let { queue.add(it to 0) }
        }

        var processed = 0
        var errors = 0
        val collectedTitles = mutableListOf<String>()

        repository.upsertResearchTask(task.copy(status = "running"))
        _runState.value = ResearchRunState(
            isRunning = true,
            activeTaskId = task.id,
            maxPages = task.maxPages,
            statusNote = "Старт Silent Research…"
        )

        while (queue.isNotEmpty() && processed < task.maxPages && !stopRequested) {
            val (url, depth) = queue.removeFirst()
            if (!visited.add(url)) continue
            if (task.domainFilter.isNotBlank() && !url.contains(task.domainFilter, ignoreCase = true)) {
                continue
            }

            _runState.value = _runState.value.copy(
                currentUrl = url,
                processed = processed,
                statusNote = "Загрузка страницы ${processed + 1}/${task.maxPages} (глубина $depth)…"
            )

            val res = fetchAndStorePage(url, task.projectId, task.id)
            if (res.isSuccess) {
                val (src, links) = res.getOrThrow()
                processed++
                collectedTitles.add(src.title)
                if (depth < task.maxDepth) {
                    links.take(6).forEach { next ->
                        if (next !in visited && (task.domainFilter.isBlank() || next.contains(task.domainFilter, true))) {
                            queue.add(next to depth + 1)
                        }
                    }
                }
            } else {
                errors++
            }

            repository.upsertResearchTask(
                task.copy(
                    status = "running",
                    pagesProcessed = processed,
                    errorsCount = errors,
                    summary = "Изучено: ${collectedTitles.joinToString("; ").take(350)}"
                )
            )
            if (queue.isNotEmpty() && processed < task.maxPages && !stopRequested) {
                delay(delayMs.coerceAtLeast(300L))
            }
        }

        val finalStatus = when {
            stopRequested -> "paused"
            processed == 0 && errors > 0 -> "failed"
            else -> "completed"
        }
        repository.upsertResearchTask(
            task.copy(
                status = finalStatus,
                pagesProcessed = processed,
                errorsCount = errors,
                summary = if (collectedTitles.isEmpty()) "Страницы не извлечены (ошибок: $errors)."
                else "Готово: изучено $processed стр. (${collectedTitles.joinToString(", ").take(320)})"
            )
        )
        _runState.value = ResearchRunState(
            isRunning = false,
            processed = processed,
            maxPages = task.maxPages,
            statusNote = if (stopRequested) "Остановлено пользователем" else "Завершено: $processed стр."
        )
    }

    /**
     * Queries a user-configured SearXNG / JSON search API endpoint legally (no CAPTCHA scraping).
     */
    suspend fun querySearchApi(
        endpoint: String,
        query: String,
        apiKey: String = "",
    ): Result<List<Pair<String, String>>> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = NetworkSecurityHelper.validateLlmServerUrl(endpoint).getOrThrow()
            val encoded = java.net.URLEncoder.encode(query, "UTF-8")
            val sep = if (clean.contains("?")) "&" else "?"
            val url = if (clean.contains("{query}")) clean.replace("{query}", encoded)
            else "${clean}${sep}q=$encoded&format=json"

            val req = Request.Builder().url(url).get().apply {
                if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey")
            }.build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("API поиска ответил HTTP ${resp.code}")
                val rawBody = resp.body?.byteStream()?.use { it.readBytesBounded(512 * 1024) }
                    ?.toString(Charsets.UTF_8).orEmpty()
                val json = JSONObject(rawBody)
                val results = json.optJSONArray("results") ?: json.optJSONArray("items") ?: JSONArray()
                buildList {
                    for (i in 0 until results.length().coerceAtMost(10)) {
                        val item = results.getJSONObject(i)
                        val link = item.optString("url").ifBlank { item.optString("link") }
                        val title = item.optString("title").ifBlank { link }
                        if (NetworkSecurityHelper.validatePublicResearchUrl(link, resolveDns = false).isSuccess) {
                            add(title to link)
                        }
                    }
                }
            }
        }.recoverCatching { e ->
            throw IllegalStateException(NetworkSecurityHelper.redactSecrets(e.message ?: "Ошибка поискового API"), e)
        }
    }

    private fun canonicalizeUrl(raw: String): String {
        val trimmed = raw.trim().let { if (!it.startsWith("http://") && !it.startsWith("https://")) "https://$it" else it }
        val uri = URI(trimmed)
        return URI(uri.scheme, uri.authority, uri.path?.ifBlank { "/" }, uri.query, null).toString()
    }

    private fun java.io.InputStream.readBytesBounded(maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (total < maxBytes) {
            val n = read(buf, 0, minOf(buf.size, maxBytes - total))
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }
}
