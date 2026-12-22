package com.example.core

import android.content.Context
import com.example.data.db.NexusDatabase
import com.example.data.repository.WorkstationRepository
import com.example.domain.engine.BackupRestoreEngine
import com.example.domain.engine.DocumentLabEngine
import com.example.domain.engine.FeedbackLearningEngine
import com.example.domain.engine.InferenceManager
import com.example.domain.engine.ModelDownloadManager
import com.example.domain.engine.SpeechController
import com.example.domain.engine.WebResearchEngine
import com.example.domain.engine.WorkerEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Simple manual constructor-injected dependency container.
 * Avoids heavy DI frameworks while keeping all modules testable and decoupled.
 */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: NexusDatabase = NexusDatabase.create(appContext)
    val repository: WorkstationRepository = WorkstationRepository(database)
    val settingsStore: SettingsStore = SettingsStore(appContext)
    val secureKeyStore: SecureKeyStore = SecureKeyStore(appContext)
    val resourceMonitor: ResourceMonitor = ResourceMonitor(appContext)
    val inferenceManager: InferenceManager = InferenceManager(resourceMonitor = resourceMonitor)
    val modelDownloadManager: ModelDownloadManager = ModelDownloadManager(appContext)
    val feedbackLearningEngine: FeedbackLearningEngine = FeedbackLearningEngine(repository)
    val webResearchEngine: WebResearchEngine = WebResearchEngine(repository)
    val workerEngine: WorkerEngine = WorkerEngine(
        repository = repository,
        researchEngine = webResearchEngine,
        inferenceManager = inferenceManager,
        settingsStore = settingsStore,
        secureKeyStore = secureKeyStore,
    )
    val documentLabEngine: DocumentLabEngine = DocumentLabEngine(appContext)
    val backupRestoreEngine: BackupRestoreEngine = BackupRestoreEngine(appContext, repository)
    val speechController: SpeechController = SpeechController(appContext)

    init {
        appScope.launch {
            NexusDatabase.seedIfEmpty(database)
            val recovered = repository.recoverInterruptedWorkerTasks()
            if (recovered > 0) {
                com.example.service.WorkerRecoveryWorker.enqueueRecoveryCheck(appContext)
            }
        }
    }
}
