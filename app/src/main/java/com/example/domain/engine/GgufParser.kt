package com.example.domain.engine

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class GgufMetadata(
    val isValid: Boolean,
    val version: Int = 0,
    val tensorCount: Long = 0L,
    val metadataKvCount: Long = 0L,
    val architecture: String = "",
    val modelName: String = "",
    val trainedContextLength: Int = 0,
    val quantizationLabel: String = "",
    val fileSizeBytes: Long = 0L,
    val errorMessage: String = "",
    val sampleKeys: Map<String, String> = emptyMap(),
)

/**
 * Pure-Kotlin binary parser for GGUF v2/v3 headers (little-endian).
 * Reads only the header and metadata table without loading tensor weights into RAM.
 */
object GgufParser {
    private const val GGUF_MAGIC = 0x46554747 // "GGUF" LE
    private const val MAX_KV_SCAN = 128
    private const val MAX_STRING_BYTES = 8192

    fun parseFile(file: File): GgufMetadata {
        if (!file.exists() || !file.isFile) {
            return GgufMetadata(isValid = false, errorMessage = "Файл не найден")
        }
        return runCatching {
            FileInputStream(file).use { fis ->
                parseStream(BufferedInputStream(fis, 32 * 1024), file.length())
            }
        }.getOrElse { e ->
            GgufMetadata(
                isValid = false,
                fileSizeBytes = file.length(),
                errorMessage = "Ошибка чтения GGUF: ${e.message ?: e::class.simpleName}"
            )
        }
    }

    fun parseBytes(bytes: ByteArray): GgufMetadata {
        return runCatching {
            parseStream(bytes.inputStream(), bytes.size.toLong())
        }.getOrElse { e ->
            GgufMetadata(
                isValid = false,
                fileSizeBytes = bytes.size.toLong(),
                errorMessage = "Ошибка парсинга: ${e.message}"
            )
        }
    }

    fun parseStream(stream: InputStream, totalSize: Long): GgufMetadata {
        val dis = DataInputStream(stream)
        val magic = readUInt32LE(dis)
        if (magic != GGUF_MAGIC) {
            return GgufMetadata(
                isValid = false,
                fileSizeBytes = totalSize,
                errorMessage = "Неверная сигнатура: ожидается GGUF (0x46554747)"
            )
        }

        val version = readUInt32LE(dis)
        if (version !in 2..3) {
            return GgufMetadata(
                isValid = false,
                version = version,
                fileSizeBytes = totalSize,
                errorMessage = "Неподдерживаемая версия GGUF: v$version (поддерживаются v2/v3)"
            )
        }

        val tensorCount = readUInt64LE(dis)
        val kvCount = readUInt64LE(dis)

        val collected = linkedMapOf<String, String>()
        var arch = ""
        var name = ""
        var ctxLen = 0
        var fileType = -1

        val scanLimit = kvCount.coerceAtMost(MAX_KV_SCAN.toLong()).toInt()
        for (i in 0 until scanLimit) {
            val key = readGgufString(dis) ?: break
            val valueType = readUInt32LE(dis)
            val parsedVal = readGgufValue(dis, valueType, maxBytesToKeep = 256)
                ?: break

            if (collected.size < 24 && parsedVal.isNotEmpty() && !parsedVal.startsWith("[array")) {
                collected[key] = parsedVal
            }

            when {
                key == "general.architecture" -> arch = parsedVal
                key == "general.name" -> name = parsedVal
                key == "general.file_type" -> fileType = parsedVal.toIntOrNull() ?: -1
                key.endsWith(".context_length") -> ctxLen = parsedVal.toIntOrNull() ?: ctxLen
            }
        }

        val quantLabel = mapFileTypeToQuant(fileType)
        return GgufMetadata(
            isValid = true,
            version = version,
            tensorCount = tensorCount,
            metadataKvCount = kvCount,
            architecture = arch,
            modelName = name,
            trainedContextLength = ctxLen,
            quantizationLabel = quantLabel,
            fileSizeBytes = totalSize,
            sampleKeys = collected,
        )
    }

    fun checkCompatibility(
        meta: GgufMetadata,
        availableRamBytes: Long,
        totalRamBytes: Long,
        isArm64: Boolean,
    ): Pair<Boolean, String> {
        if (!meta.isValid) return false to meta.errorMessage
        if (!isArm64) {
            return false to "GGUF v${meta.version} (${meta.architecture.ifBlank { "?" }}) валиден, но текущая ABI не arm64-v8a — локальный запуск llama.cpp недоступен (используйте внешний сервер)."
        }
        val sizeMb = meta.fileSizeBytes / (1024L * 1024L)
        val availMb = availableRamBytes / (1024L * 1024L)
        val totalMb = totalRamBytes / (1024L * 1024L)
        val estimatedNeededMb = (sizeMb * 1.25).toLong() + 450L

        if (totalMb in 1..3800 && sizeMb > 1400) {
            return false to "Риск OOM: модель ${sizeMb} МБ слишком велика для устройства (${totalMb} МБ RAM)."
        }
        if (estimatedNeededMb > availMb && availMb > 0) {
            return true to "Внимание: требуется ~${estimatedNeededMb} МБ RAM, свободно ${availMb} МБ. Закройте фоновые приложения или снизьте context length."
        }
        return true to "Совместима: GGUF v${meta.version}, ${meta.architecture.ifBlank { "auto" }}, ${meta.quantizationLabel.ifBlank { "quant?" }}, ~${estimatedNeededMb} МБ RAM."
    }

    private fun readUInt32LE(dis: DataInputStream): Int {
        val b = ByteArray(4)
        dis.readFully(b)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int
    }

    private fun readUInt64LE(dis: DataInputStream): Long {
        val b = ByteArray(8)
        dis.readFully(b)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).long
    }

    private fun readGgufString(dis: DataInputStream): String? {
        val len = readUInt64LE(dis)
        if (len < 0 || len > 16_000_000L) return null
        return if (len <= MAX_STRING_BYTES) {
            val buf = ByteArray(len.toInt())
            dis.readFully(buf)
            String(buf, Charsets.UTF_8)
        } else {
            val buf = ByteArray(MAX_STRING_BYTES)
            dis.readFully(buf)
            skipFully(dis, len - MAX_STRING_BYTES)
            String(buf, Charsets.UTF_8) + "…"
        }
    }

    private fun readGgufValue(dis: DataInputStream, type: Int, maxBytesToKeep: Int): String? {
        return when (type) {
            0 -> (dis.readUnsignedByte()).toString() // UINT8
            1 -> (dis.readByte()).toString() // INT8
            2 -> {
                val b = ByteArray(2); dis.readFully(b)
                (ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF).toString()
            }
            3 -> {
                val b = ByteArray(2); dis.readFully(b)
                ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).short.toString()
            }
            4 -> (readUInt32LE(dis).toLong() and 0xFFFFFFFFL).toString() // UINT32
            5 -> readUInt32LE(dis).toString() // INT32
            6 -> {
                val b = ByteArray(4); dis.readFully(b)
                ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).float.toString()
            }
            7 -> (dis.readUnsignedByte() != 0).toString() // BOOL
            8 -> readGgufString(dis)?.take(maxBytesToKeep) // STRING
            9 -> { // ARRAY
                val elemType = readUInt32LE(dis)
                val count = readUInt64LE(dis)
                if (count < 0 || count > 2_000_000L) return null
                skipArrayElements(dis, elemType, count)
                "[array:$count]"
            }
            10, 11 -> readUInt64LE(dis).toString() // UINT64 / INT64
            12 -> {
                val b = ByteArray(8); dis.readFully(b)
                ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).double.toString()
            }
            else -> null
        }
    }

    private fun skipArrayElements(dis: DataInputStream, elemType: Int, count: Long) {
        val fixedSize = when (elemType) {
            0, 1, 7 -> 1L
            2, 3 -> 2L
            4, 5, 6 -> 4L
            10, 11, 12 -> 8L
            else -> -1L
        }
        if (fixedSize > 0) {
            skipFully(dis, fixedSize * count)
            return
        }
        // String array (type 8)
        if (elemType == 8) {
            for (i in 0 until count) {
                val sLen = readUInt64LE(dis)
                if (sLen > 0) skipFully(dis, sLen)
            }
        }
    }

    private fun skipFully(dis: DataInputStream, bytes: Long) {
        var remaining = bytes
        val buf = ByteArray(4096)
        while (remaining > 0) {
            val toRead = remaining.coerceAtMost(buf.size.toLong()).toInt()
            val n = dis.read(buf, 0, toRead)
            if (n <= 0) break
            remaining -= n
        }
    }

    fun inferQuantFromFilename(name: String): String {
        val regex = Regex("(IQ[1-4]_[A-Z0-9]+|Q[2-8]_[A-Z0-9_]+|F16|F32|BF16)", RegexOption.IGNORE_CASE)
        return regex.find(name)?.value?.uppercase() ?: ""
    }

    private fun mapFileTypeToQuant(fileType: Int): String = when (fileType) {
        0 -> "F32"
        1 -> "F16"
        2 -> "Q4_0"
        3 -> "Q4_1"
        7 -> "Q8_0"
        8 -> "Q8_1"
        10 -> "Q2_K"
        11 -> "Q3_K_S"
        12 -> "Q3_K_M"
        13 -> "Q3_K_L"
        14 -> "Q4_K_S"
        15 -> "Q4_K_M"
        16 -> "Q5_K_S"
        17 -> "Q5_K_M"
        18 -> "Q6_K"
        19 -> "IQ2_XXS"
        20 -> "IQ2_XS"
        22 -> "IQ3_XXS"
        25 -> "IQ4_NL"
        29 -> "IQ4_XS"
        else -> ""
    }
}
