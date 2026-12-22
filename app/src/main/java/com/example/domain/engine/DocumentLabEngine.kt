package com.example.domain.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.repository.WorkstationRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class LoadedDocument(
    val fileName: String,
    val extension: String,
    val sizeBytes: Long,
    val sha256: String,
    val contentText: String,
    val summary: String,
    val uriString: String,
)

/**
 * Document Lab engine backed by Android Storage Access Framework (zero broad permissions).
 * Reads TXT, MD, CSV, JSON, XML, C++, Java, Python, ZIP entries, GGUF headers, and binary fallbacks.
 */
class DocumentLabEngine(private val context: Context) {

    suspend fun loadFromUri(uri: Uri, maxBytes: Int = 5 * 1024 * 1024): Result<LoadedDocument> =
        withContext(Dispatchers.IO) {
            runCatching {
                val (fileName, reportedSize) = queryDisplayNameAndSize(uri)
                val ext = fileName.substringAfterLast('.', "").lowercase()
                val rawBytes = context.contentResolver.openInputStream(uri)?.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (total < maxBytes) {
                        val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.toByteArray()
                } ?: error("Не удалось открыть файл через SAF")

                val sha = MessageDigest.getInstance("SHA-256")
                    .digest(rawBytes).joinToString("") { "%02x".format(it) }

                val text = when (ext) {
                    "zip", "docx", "xlsx" -> extractZipListing(rawBytes, ext)
                    "gguf" -> {
                        val meta = GgufParser.parseBytes(rawBytes)
                        if (meta.isValid) {
                            buildString {
                                appendLine("GGUF v${meta.version}")
                                appendLine("Архитектура: ${meta.architecture}")
                                appendLine("Имя: ${meta.modelName}")
                                appendLine("Квантование: ${meta.quantizationLabel}")
                                appendLine("Тензоров: ${meta.tensorCount}")
                                appendLine("KV ключей: ${meta.metadataKvCount}")
                                appendLine("Контекст обучения: ${meta.trainedContextLength}")
                                appendLine()
                                appendLine("--- Примеры метаданных ---")
                                meta.sampleKeys.forEach { (k, v) -> appendLine("$k = $v") }
                            }
                        } else "Невалидный GGUF: ${meta.errorMessage}"
                    }
                    "bin", "dat", "obj", "stl", "bfs" -> {
                        if (ext == "obj" && looksLikeText(rawBytes)) {
                            rawBytes.toString(Charsets.UTF_8)
                        } else {
                            "Бинарный файл .$ext (${rawBytes.size} байт). Сигнатура: ${BinaryAnalyzerEngine.detectSignature(rawBytes)}.\n\n" +
                                BinaryAnalyzerEngine.formatHexPreview(rawBytes, 0, 512)
                        }
                    }
                    else -> {
                        if (looksLikeText(rawBytes)) rawBytes.toString(Charsets.UTF_8)
                        else "Двоичные данные (${rawBytes.size} байт). Используйте Binary Format Analyzer для HEX-просмотра."
                    }
                }

                val summary = buildExtractiveSummary(fileName, ext, text)
                LoadedDocument(
                    fileName = fileName,
                    extension = ext,
                    sizeBytes = maxOf(reportedSize, rawBytes.size.toLong()),
                    sha256 = sha,
                    contentText = text,
                    summary = summary,
                    uriString = uri.toString(),
                )
            }
        }

    private fun extractZipListing(bytes: ByteArray, ext: String): String = buildString {
        appendLine("Архив .$ext — содержимое:")
        var count = 0
        runCatching {
            ZipInputStream(bytes.inputStream()).use { zis ->
                var entry = zis.nextEntry
                while (entry != null && count < 120) {
                    appendLine("• ${entry.name} (${if (entry.size >= 0) "${entry.size} Б" else "compressed"})")
                    if (ext == "docx" && entry.name == "word/document.xml") {
                        val xml = zis.readBytes().toString(Charsets.UTF_8)
                        val stripped = xml.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                        appendLine("\n--- Извлечённый текст DOCX ---")
                        appendLine(stripped.take(8000))
                    }
                    count++
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }.onFailure { appendLine("Ошибка чтения ZIP: ${it.message}") }
        if (count == 0) appendLine("(Архив пуст или зашифрован)")
    }

    fun searchInDocument(text: String, query: String): List<Pair<Int, String>> {
        if (query.isBlank()) return emptyList()
        return text.lineSequence().mapIndexedNotNull { idx, line ->
            if (line.contains(query, ignoreCase = true)) (idx + 1) to line.take(180) else null
        }.take(60).toList()
    }

    fun diffLines(left: String, right: String): String {
        val a = left.lines()
        val b = right.lines()
        val max = maxOf(a.size, b.size).coerceAtMost(200)
        var changes = 0
        val out = StringBuilder()
        for (i in 0 until max) {
            val la = a.getOrNull(i)
            val rb = b.getOrNull(i)
            if (la != rb) {
                changes++
                if (la != null) out.appendLine("- [${i + 1}] $la")
                if (rb != null) out.appendLine("+ [${i + 1}] $rb")
            }
        }
        return if (changes == 0) "Файлы идентичны (в пределах $max строк)."
        else "Обнаружено расхождений: $changes\n\n$out"
    }

    fun buildExtractiveSummary(fileName: String, ext: String, text: String): String {
        val lines = text.lines().filter { it.isNotBlank() }
        val wordCount = text.split(Regex("\\s+")).count { it.isNotBlank() }
        val head = lines.take(4).joinToString(" • ") { it.take(90) }
        return "Файл: $fileName (.$ext) | Строк: ${lines.size} | Слов: $wordCount\nНачало: $head"
    }

    private fun looksLikeText(bytes: ByteArray): Boolean {
        val sample = bytes.take(1024)
        if (sample.isEmpty()) return true
        val nulls = sample.count { it.toInt() == 0 }
        return nulls < sample.size / 10
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        var name = "document.txt"
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
            }
        }
        return name to size
    }
}
