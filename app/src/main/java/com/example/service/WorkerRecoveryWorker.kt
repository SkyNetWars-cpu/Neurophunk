package com.example.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.NexusLocalApp

/**
 * WorkManager recovery worker triggered after app restart or process death.
 * Safely detects tasks left in "running" state, marks stuck checkpoints as "Interrupted",
 * and logs recovery availability without re-running irreversible steps automatically.
 */
class WorkerRecoveryWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? NexusLocalApp ?: return Result.success()
        val repo = app.container.repository
        val recoveredCount = repo.recoverInterruptedWorkerTasks()
        if (recoveredCount > 0) {
            repo.workerTasksNeedingNotice(recoveredCount)
        }
        return Result.success()
    }

    private suspend fun com.example.data.repository.WorkstationRepository.workerTasksNeedingNotice(count: Int) {
        val stuck = db.workerDao().getAllTasks().filter { it.status == "interrupted" }
        stuck.forEach { task ->
            logWorker(
                task.id,
                "WARN",
                "Обнаружено прерывание процесса ($count). Задача готова к безопасному возобновлению с контрольной точки."
            )
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "nexus_worker_recovery_check"

        fun enqueueRecoveryCheck(context: Context) {
            val request = OneTimeWorkRequestBuilder<WorkerRecoveryWorker>().build()
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    androidx.work.ExistingWorkPolicy.KEEP,
                    request,
                )
            }
        }
    }
}
