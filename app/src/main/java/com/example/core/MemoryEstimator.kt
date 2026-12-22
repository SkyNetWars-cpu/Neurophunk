package com.example.core

import com.example.data.db.ModelEntity
import kotlin.math.max

/**
 * Hardware performance profiles tuned for Snapdragon 865 (1 Prime + 3 Perf + 4 Efficiency cores)
 * and scalable to higher-RAM devices. Note: thread scaling on mobile CPUs is non-linear.
 */
enum class PerformanceProfile(
    val label: String,
    val recommendedThreads: Int,
    val recommendedContext: Int,
    val recommendedBatchSize: Int,
    val description: String,
) {
    ECO("Экономный", 2, 1024, 128, "Меньше нагрева и расхода батареи (2 потока)"),
    BALANCED("Сбалансированный (S865)", 4, 2048, 512, "Оптимум для Snapdragon 865: 4 perf/prime потока"),
    PERFORMANCE("Максимум", 6, 4096, 512, "Выше пиковое потребление RAM и возможен троттлинг (6–8 потоков)"),
}

data class RamRequirementEstimate(
    val weightsMb: Long,
    val kvCacheMb: Long,
    val computeBuffersMb: Long,
    val nativeOverheadMb: Long,
    val androidReserveMb: Long,
    val totalRequiredMb: Long,
    val availableRamMb: Long,
    val totalRamMb: Long,
    val isSafeToLoad: Boolean,
    val riskLevel: String, // SAFE | WARN | BLOCK
    val explanation: String,
)

/**
 * Realistic RAM estimator for GGUF inference on Android.
 * Never relies on file size alone — accounts for KV-cache, compute scratch buffers,
 * native runtime overhead, and mandatory Android OS headroom.
 */
object MemoryEstimator {

    fun estimate(
        fileSizeBytes: Long,
        contextLength: Int,
        batchSize: Int,
        architecture: String,
        availableRamBytes: Long,
        totalRamBytes: Long,
    ): RamRequirementEstimate {
        val weightsMb = max(1L, fileSizeBytes / (1024L * 1024L))
        val ctx = contextLength.coerceIn(256, 32768)
        val batch = batchSize.coerceIn(32, 2048)

        // Architecture-aware KV cache estimation per 1024 tokens (FP16 K+V approx)
        val kvMbPer1k = when {
            architecture.contains("qwen", true) && weightsMb < 1400 -> 48L
            architecture.contains("llama", true) && weightsMb < 2600 -> 112L
            architecture.contains("gemma", true) -> 96L
            architecture.contains("phi", true) -> 128L
            weightsMb >= 3800 -> 256L
            weightsMb >= 1900 -> 128L
            else -> 64L
        }
        val kvCacheMb = max(32L, (kvMbPer1k * ctx) / 1024L)

        // GGML compute scratch buffers grow with batch size & model width
        val computeBuffersMb = (96L + (batch / 128L) * 48L + (weightsMb / 10L).coerceAtMost(220L))

        // Native llama.cpp runtime, mmap paging overhead, tokenizer tables
        val nativeOverheadMb = 180L

        // Reserve memory so Android OS & Compose UI don't trigger LMK/OOM killer
        val totalRamMb = (totalRamBytes / (1024L * 1024L)).coerceAtLeast(1024L)
        val availableRamMb = (availableRamBytes / (1024L * 1024L)).coerceAtLeast(0L)
        val androidReserveMb = when {
            totalRamMb >= 10_000 -> 1800L
            totalRamMb >= 7_000 -> 1400L
            totalRamMb >= 5_000 -> 1100L
            else -> 900L
        }

        val totalRequiredMb = weightsMb + kvCacheMb + computeBuffersMb + nativeOverheadMb
        val safeBudgetMb = (availableRamMb - 256L).coerceAtLeast(0L)
        val totalSafeCapMb = (totalRamMb - androidReserveMb).coerceAtLeast(512L)

        val (risk, safe, note) = when {
            totalRequiredMb > totalSafeCapMb -> Triple(
                "BLOCK",
                false,
                "Высокий риск OOM: нужно ~${totalRequiredMb} МБ (веса ${weightsMb} + KV ${kvCacheMb} + буферы ${computeBuffersMb} + runtime ${nativeOverheadMb}), безопасный предел устройства ~${totalSafeCapMb} МБ (резерв Android ${androidReserveMb} МБ)."
            )
            availableRamMb > 0 && totalRequiredMb > safeBudgetMb -> Triple(
                "WARN",
                false,
                "Недостаточно свободной RAM: требуется ~${totalRequiredMb} МБ, свободно ${availableRamMb} МБ. Закройте фоновые приложения или уменьшите context length."
            )
            availableRamMb > 0 && totalRequiredMb > (safeBudgetMb * 0.80f).toLong() -> Triple(
                "WARN",
                true,
                "Впритык по памяти (~${totalRequiredMb}/${availableRamMb} МБ). Рекомендуется снизить context до 1024–2048."
            )
            else -> Triple(
                "SAFE",
                true,
                "Безопасно: ~${totalRequiredMb} МБ (веса ${weightsMb} + KV ${kvCacheMb} + буферы ${computeBuffersMb} + runtime ${nativeOverheadMb})."
            )
        }

        return RamRequirementEstimate(
            weightsMb = weightsMb,
            kvCacheMb = kvCacheMb,
            computeBuffersMb = computeBuffersMb,
            nativeOverheadMb = nativeOverheadMb,
            androidReserveMb = androidReserveMb,
            totalRequiredMb = totalRequiredMb,
            availableRamMb = availableRamMb,
            totalRamMb = totalRamMb,
            isSafeToLoad = safe,
            riskLevel = risk,
            explanation = note,
        )
    }

    fun estimateForModel(model: ModelEntity, availableRamBytes: Long, totalRamBytes: Long): RamRequirementEstimate =
        estimate(
            fileSizeBytes = model.fileSizeBytes,
            contextLength = model.contextLength,
            batchSize = model.batchSize,
            architecture = model.architecture,
            availableRamBytes = availableRamBytes,
            totalRamBytes = totalRamBytes,
        )
}
