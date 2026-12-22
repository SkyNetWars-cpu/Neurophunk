package com.example.core

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import java.io.File
import kotlin.math.max

data class DeviceTelemetry(
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val appHeapUsedBytes: Long,
    val appHeapMaxBytes: Long,
    val lowMemory: Boolean,
    val totalStorageBytes: Long,
    val availableStorageBytes: Long,
    val cpuCores: Int,
    val supportedAbis: List<String>,
    val isArm64: Boolean,
    val thermalStatusLabel: String,
    val thermalSeverity: Int,
    val recommendedThreads: Int,
    val recommendedMaxModelMb: Int,
    val socHint: String,
) {
    val usedRamBytes: Long get() = max(0L, totalRamBytes - availableRamBytes)
    val ramUsageFraction: Float
        get() = if (totalRamBytes > 0) (usedRamBytes.toFloat() / totalRamBytes).coerceIn(0f, 1f) else 0f
    val storageUsageFraction: Float
        get() = if (totalStorageBytes > 0) {
            ((totalStorageBytes - availableStorageBytes).toFloat() / totalStorageBytes).coerceIn(0f, 1f)
        } else 0f
}

/**
 * Queries real Android hardware telemetry without root or restricted APIs.
 * Tuned for memory-safe operation on Snapdragon 865 (6-8 GB RAM) and future devices.
 */
class ResourceMonitor(private val context: Context) {

    fun snapshot(): DeviceTelemetry {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val runtime = Runtime.getRuntime()
        val heapUsed = runtime.totalMemory() - runtime.freeMemory()
        val heapMax = runtime.maxMemory()

        val modelsDir = File(context.filesDir, "models").apply { mkdirs() }
        val stat = runCatching { StatFs(modelsDir.absolutePath) }.getOrNull()
        val totalStorage = stat?.totalBytes ?: 0L
        val availStorage = stat?.availableBytes ?: 0L

        val abis = Build.SUPPORTED_ABIS?.toList() ?: emptyList()
        val isArm64 = abis.any { it.equals("arm64-v8a", ignoreCase = true) }
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

        // Snapdragon 865 has 1 prime + 3 perf + 4 efficiency cores: 4 threads keeps thermals sane.
        val recommendedThreads = when {
            cores >= 8 -> 4
            cores >= 4 -> 3
            else -> max(1, cores - 1)
        }

        val totalRamGb = memInfo.totalMem / (1024.0 * 1024.0 * 1024.0)
        // Reserve ~2.8 GB for Android OS, UI, Room, and KV cache.
        val recommendedMaxMb = when {
            totalRamGb >= 11.0 -> 5600
            totalRamGb >= 7.2 -> 3200
            totalRamGb >= 5.2 -> 2100
            totalRamGb >= 3.5 -> 1100
            else -> 600
        }

        val (thermalLabel, thermalSeverity) = readThermalStatus()
        val socHint = readSocHint()

        return DeviceTelemetry(
            totalRamBytes = memInfo.totalMem,
            availableRamBytes = memInfo.availMem,
            appHeapUsedBytes = heapUsed,
            appHeapMaxBytes = heapMax,
            lowMemory = memInfo.lowMemory,
            totalStorageBytes = totalStorage,
            availableStorageBytes = availStorage,
            cpuCores = cores,
            supportedAbis = abis,
            isArm64 = isArm64,
            thermalStatusLabel = thermalLabel,
            thermalSeverity = thermalSeverity,
            recommendedThreads = recommendedThreads,
            recommendedMaxModelMb = recommendedMaxMb,
            socHint = socHint,
        )
    }

    private fun readThermalStatus(): Pair<String, Int> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return "Недоступно (API < 29)" to 0
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return "Недоступно" to 0
        return when (val status = pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "Норма" to 0
            PowerManager.THERMAL_STATUS_LIGHT -> "Лёгкий нагрев" to 1
            PowerManager.THERMAL_STATUS_MODERATE -> "Умеренный нагрев" to 2
            PowerManager.THERMAL_STATUS_SEVERE -> "Высокий нагрев" to 3
            PowerManager.THERMAL_STATUS_CRITICAL -> "Критический" to 4
            PowerManager.THERMAL_STATUS_EMERGENCY -> "Аварийный" to 5
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Перегрев" to 6
            else -> "Код $status" to 1
        }
    }

    private fun readSocHint(): String {
        val parts = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (Build.SOC_MODEL.isNotBlank() && Build.SOC_MODEL != "unknown") {
                parts.add(Build.SOC_MODEL)
            }
        }
        if (parts.isEmpty() && Build.HARDWARE.isNotBlank()) {
            parts.add(Build.HARDWARE)
        }
        if (Build.MODEL.isNotBlank()) parts.add(Build.MODEL)
        return parts.joinToString(" • ").ifBlank { "Android Device" }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 Б"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(java.util.Locale.US, "%.2f ГБ", bytes / gb)
            bytes >= mb -> String.format(java.util.Locale.US, "%.1f МБ", bytes / mb)
            bytes >= kb -> String.format(java.util.Locale.US, "%.1f КБ", bytes / kb)
            else -> "$bytes Б"
        }
    }
}
