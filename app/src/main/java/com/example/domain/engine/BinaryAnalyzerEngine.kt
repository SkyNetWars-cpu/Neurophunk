package com.example.domain.engine

import kotlin.math.ln

data class BinaryAnalysisReport(
    val fileName: String,
    val sizeBytes: Long,
    val detectedSignature: String,
    val overallEntropy: Double,
    val blockEntropies: List<Float>,
    val hexPreview: String,
    val interestingStrings: List<Pair<Long, String>>,
    val repeatingBlocksHint: String,
    val hypotheses: List<String>,
)

/**
 * Pure-Kotlin Binary Format Analyzer.
 * Computes real Shannon entropy, detects magic signatures, formats HEX dumps,
 * finds ASCII string tables with offsets, diffs binaries, and generates C++/Python parser stubs.
 */
object BinaryAnalyzerEngine {

    private data class Sig(val name: String, val magic: ByteArray)

    private val signatures = listOf(
        Sig("GGUF Model", byteArrayOf(0x47, 0x47, 0x55, 0x46)),
        Sig("ELF Executable", byteArrayOf(0x7F, 0x45, 0x4C, 0x46)),
        Sig("PE / DOS MZ", byteArrayOf(0x4D, 0x5A)),
        Sig("ZIP / DOCX / APK", byteArrayOf(0x50, 0x4B, 0x03, 0x04)),
        Sig("PNG Image", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)),
        Sig("JPEG Image", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())),
        Sig("PDF Document", byteArrayOf(0x25, 0x50, 0x44, 0x46)),
        Sig("SQLite 3 DB", "SQLite format 3".toByteArray(Charsets.US_ASCII)),
        Sig("WebAssembly", byteArrayOf(0x00, 0x61, 0x73, 0x6D)),
        Sig("RIFF Container", byteArrayOf(0x52, 0x49, 0x46, 0x46)),
        Sig("GZIP Archive", byteArrayOf(0x1F, 0x8B.toByte())),
        Sig("Ogg Media", byteArrayOf(0x4F, 0x67, 0x67, 0x53)),
    )

    fun analyze(fileName: String, bytes: ByteArray, hexOffset: Int = 0): BinaryAnalysisReport {
        val sig = detectSignature(bytes)
        val overallEntropy = shannonEntropy(bytes)
        val blocks = computeBlockEntropies(bytes, numBlocks = 32)
        val hex = formatHexPreview(bytes, hexOffset, 512)
        val strings = extractAsciiStrings(bytes, minLen = 5, limit = 30)
        val repeats = detectRepeatingChunks(bytes)
        val hypotheses = buildHypotheses(bytes, sig, overallEntropy, strings)

        return BinaryAnalysisReport(
            fileName = fileName,
            sizeBytes = bytes.size.toLong(),
            detectedSignature = sig,
            overallEntropy = overallEntropy,
            blockEntropies = blocks,
            hexPreview = hex,
            interestingStrings = strings,
            repeatingBlocksHint = repeats,
            hypotheses = hypotheses,
        )
    }

    fun detectSignature(bytes: ByteArray): String {
        for (s in signatures) {
            if (bytes.size >= s.magic.size &&
                s.magic.indices.all { bytes[it] == s.magic[it] }
            ) {
                return s.name
            }
        }
        val headHex = bytes.take(4).joinToString(" ") { "%02X".format(it) }
        return if (headHex.isBlank()) "Пустой файл" else "Неизвестный формат ($headHex)"
    }

    fun shannonEntropy(bytes: ByteArray): Double {
        if (bytes.isEmpty()) return 0.0
        val counts = IntArray(256)
        for (b in bytes) counts[b.toInt() and 0xFF]++
        var h = 0.0
        val len = bytes.size.toDouble()
        for (c in counts) {
            if (c > 0) {
                val p = c / len
                h -= p * (ln(p) / ln(2.0))
            }
        }
        return h.coerceIn(0.0, 8.0)
    }

    fun computeBlockEntropies(bytes: ByteArray, numBlocks: Int = 32): List<Float> {
        if (bytes.isEmpty()) return emptyList()
        val count = numBlocks.coerceAtMost(bytes.size)
        val blockSize = (bytes.size / count).coerceAtLeast(1)
        return (0 until count).map { i ->
            val start = i * blockSize
            val end = if (i == count - 1) bytes.size else (start + blockSize).coerceAtMost(bytes.size)
            shannonEntropy(bytes.copyOfRange(start, end)).toFloat()
        }
    }

    fun formatHexPreview(bytes: ByteArray, offset: Int = 0, length: Int = 512): String {
        if (bytes.isEmpty()) return "(пусто)"
        val start = offset.coerceIn(0, (bytes.size - 1).coerceAtLeast(0))
        val end = (start + length).coerceAtMost(bytes.size)
        val sb = StringBuilder()
        var pos = start
        while (pos < end) {
            sb.append("%06X  ".format(pos))
            val rowEnd = (pos + 16).coerceAtMost(end)
            for (i in pos until pos + 16) {
                if (i < rowEnd) sb.append("%02X ".format(bytes[i])) else sb.append("   ")
                if (i == pos + 7) sb.append(' ')
            }
            sb.append(" |")
            for (i in pos until rowEnd) {
                val c = bytes[i].toInt() and 0xFF
                sb.append(if (c in 32..126) c.toChar() else '.')
            }
            sb.appendLine("|")
            pos += 16
        }
        return sb.toString().trimEnd()
    }

    fun extractAsciiStrings(bytes: ByteArray, minLen: Int = 5, limit: Int = 30): List<Pair<Long, String>> {
        val result = mutableListOf<Pair<Long, String>>()
        val current = StringBuilder()
        var startOffset = 0L
        for (i in bytes.indices) {
            val c = bytes[i].toInt() and 0xFF
            if (c in 32..126) {
                if (current.isEmpty()) startOffset = i.toLong()
                current.append(c.toChar())
            } else {
                if (current.length >= minLen) {
                    result.add(startOffset to current.toString().take(80))
                    if (result.size >= limit) return result
                }
                current.setLength(0)
            }
        }
        if (current.length >= minLen && result.size < limit) {
            result.add(startOffset to current.toString().take(80))
        }
        return result
    }

    fun detectRepeatingChunks(bytes: ByteArray, chunkSize: Int = 16): String {
        if (bytes.size < chunkSize * 2) return "Файл слишком мал для анализа повторяющихся блоков."
        val seen = HashMap<String, Int>()
        val limit = bytes.size.coerceAtMost(64 * 1024)
        var offset = 0
        while (offset + chunkSize <= limit) {
            val key = bytes.copyOfRange(offset, offset + chunkSize).joinToString("") { "%02X".format(it) }
            seen[key] = (seen[key] ?: 0) + 1
            offset += chunkSize
        }
        val repeated = seen.entries.filter { it.value >= 3 }.sortedByDescending { it.value }.take(3)
        if (repeated.isEmpty()) return "Частых повторяющихся 16-байтных блоков не найдено."
        return repeated.joinToString("\n") { (hex, cnt) -> "×$cnt  ${hex.take(16)}…${hex.takeLast(8)}" }
    }

    fun diffBinaries(a: ByteArray, b: ByteArray, limit: Int = 32): String {
        val maxLen = minOf(a.size, b.size)
        val diffs = mutableListOf<String>()
        for (i in 0 until maxLen) {
            if (a[i] != b[i]) {
                diffs.add("%06X: %02X -> %02X".format(i, a[i], b[i]))
                if (diffs.size >= limit) break
            }
        }
        val sizeNote = "Размер A: ${a.size} Б | Размер B: ${b.size} Б"
        return if (diffs.isEmpty() && a.size == b.size) "$sizeNote\nФайлы побайтово идентичны."
        else "$sizeNote\nПервые отличия:\n${diffs.joinToString("\n")}"
    }

    fun generatePythonStub(fileName: String, magicHex: String): String = """
        # Черновик парсера для $fileName (гипотеза — проверьте на нескольких образцах!)
        import struct

        def parse_header(path: str):
            with open(path, "rb") as f:
                magic = f.read(4)
                print("Magic:", magic.hex(), "(expected sample: $magicHex)")
                u32_fields = struct.unpack("<4I", f.read(16))
                print("Header uint32 LE:", u32_fields)

        if __name__ == "__main__":
            parse_header("$fileName")
    """.trimIndent()

    fun generateCppStub(fileName: String, magicHex: String): String = """
        // Черновик парсера для $fileName (требует проверки на образцах!)
        #include <cstdint>
        #include <fstream>
        #include <iostream>

        #pragma pack(push, 1)
        struct SampleHeader {
            uint8_t  magic[4];   // образец: $magicHex
            uint32_t field0;
            uint32_t field1;
            uint32_t field2;
        };
        #pragma pack(pop)

        int main() {
            std::ifstream in("$fileName", std::ios::binary);
            SampleHeader h{};
            if (in.read(reinterpret_cast<char*>(&h), sizeof(h))) {
                std::cout << "field0=" << h.field0 << " field1=" << h.field1 << "\n";
            }
            return 0;
        }
    """.trimIndent()

    private fun buildHypotheses(
        bytes: ByteArray,
        sig: String,
        entropy: Double,
        strings: List<Pair<Long, String>>
    ): List<String> = buildList {
        add("Определённый тип (по magic): $sig (проверьте спецификацию формата).")
        when {
            entropy >= 7.5 -> add("Энтропия ${"%.2f".format(entropy)} — данные, вероятно, сжаты (zlib/lz4) или зашифрованы.")
            entropy >= 5.5 -> add("Энтропия ${"%.2f".format(entropy)} — смешанная структура (заголовки + бинарные таблицы или код).")
            else -> add("Энтропия ${"%.2f".format(entropy)} — низкая; возможен текст, разреженные структуры или padding нулями.")
        }
        if (strings.size >= 5) add("Найдено ASCII-строк: ${strings.size} — возможна встроенная таблица имён/путей (смещение 0x${strings.first().first.toString(16)}).")
        if (bytes.size % 4 == 0 && bytes.isNotEmpty()) add("Размер кратен 4 байтам — вероятно 32-битное выравнивание записей.")
    }
}
