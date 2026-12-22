package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProjectEntity::class,
        ChatSessionEntity::class,
        ChatMessageEntity::class,
        ContextSummaryEntity::class,
        MemoryEntity::class,
        FeedbackRuleEntity::class,
        SystemPromptEntity::class,
        ModelEntity::class,
        ResearchTaskEntity::class,
        ResearchSourceEntity::class,
        WorkerTaskEntity::class,
        WorkerLogEntity::class,
        WorkerStepCheckpointEntity::class,
        BenchmarkResultEntity::class,
        SkillEntity::class,
        DocumentRecordEntity::class,
        DatasetEntryEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class NexusDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun chatDao(): ChatDao
    abstract fun memoryDao(): MemoryDao
    abstract fun promptDao(): PromptDao
    abstract fun modelDao(): ModelDao
    abstract fun researchDao(): ResearchDao
    abstract fun workerDao(): WorkerDao
    abstract fun benchmarkDao(): BenchmarkDao
    abstract fun skillDao(): SkillDao
    abstract fun documentDao(): DocumentDao
    abstract fun datasetDao(): DatasetDao

    enum class FtsMode { NONE, FTS4, FTS5 }

    @Volatile
    var ftsMode: FtsMode = FtsMode.NONE
        private set

    @Volatile
    var fts5Available: Boolean = false
        private set

    companion object {
        private const val DB_NAME = "nexus_local_workstation.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `worker_step_checkpoints` (
                        `id` TEXT NOT NULL,
                        `taskId` TEXT NOT NULL,
                        `stepIndex` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `toolName` TEXT NOT NULL,
                        `dependsOnIndex` INTEGER NOT NULL,
                        `successCriteria` TEXT NOT NULL,
                        `inputData` TEXT NOT NULL,
                        `outputData` TEXT NOT NULL,
                        `verifiedFacts` TEXT NOT NULL,
                        `assumptions` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `isIrreversible` INTEGER NOT NULL,
                        `attempts` INTEGER NOT NULL,
                        `errorReason` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_worker_step_checkpoints_taskId` ON `worker_step_checkpoints` (`taskId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_worker_step_checkpoints_status` ON `worker_step_checkpoints` (`status`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `benchmark_results` (
                        `id` TEXT NOT NULL,
                        `modelId` TEXT NOT NULL,
                        `modelName` TEXT NOT NULL,
                        `threads` INTEGER NOT NULL,
                        `contextLength` INTEGER NOT NULL,
                        `loadTimeMs` INTEGER NOT NULL,
                        `unloadTimeMs` INTEGER NOT NULL,
                        `ttftMs` INTEGER NOT NULL,
                        `totalTimeMs` INTEGER NOT NULL,
                        `tokensGenerated` INTEGER NOT NULL,
                        `tokensPerSecond` REAL NOT NULL,
                        `promptPreview` TEXT NOT NULL,
                        `errorMessage` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_benchmark_results_modelId` ON `benchmark_results` (`modelId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_benchmark_results_createdAt` ON `benchmark_results` (`createdAt`)")
            }
        }

        fun create(context: Context, inMemory: Boolean = false): NexusDatabase {
            val builder = if (inMemory) {
                Room.inMemoryDatabaseBuilder(context, NexusDatabase::class.java)
                    .allowMainThreadQueries()
            } else {
                Room.databaseBuilder(context, NexusDatabase::class.java, DB_NAME)
            }
            builder.addMigrations(MIGRATION_1_2)

            lateinit var dbRef: NexusDatabase
            builder.addCallback(object : Callback() {
                override fun onOpen(db: SupportSQLiteDatabase) {
                    super.onOpen(db)
                    // Room always calls onOpen right after onCreate, so initializing here runs once.
                    val mode = ensureFts(db)
                    dbRef.ftsMode = mode
                    dbRef.fts5Available = (mode == FtsMode.FTS5)
                }
            })

            dbRef = builder.build()
            return dbRef
        }

        suspend fun seedIfEmpty(db: NexusDatabase) {
            if (db.projectDao().getAll().isEmpty()) {
                db.projectDao().upsert(DatabaseSeed.defaultProject())
            }
            if (db.promptDao().getAll().isEmpty()) {
                DatabaseSeed.defaultPrompts().forEach { db.promptDao().upsert(it) }
            }
            if (db.skillDao().getAll().isEmpty()) {
                DatabaseSeed.defaultSkills().forEach { db.skillDao().upsert(it) }
            }
        }

        private fun detectFtsSupport(db: SupportSQLiteDatabase): FtsMode {
            var hasFts5 = false
            var hasFts4 = false
            runCatching {
                db.query("PRAGMA compile_options").use { cursor ->
                    while (cursor.moveToNext()) {
                        val opt = cursor.getString(0)?.uppercase().orEmpty()
                        if (opt == "ENABLE_FTS5") hasFts5 = true
                        if (opt == "ENABLE_FTS4") hasFts4 = true
                    }
                }
            }
            return when {
                hasFts5 -> FtsMode.FTS5
                hasFts4 -> FtsMode.FTS4
                else -> FtsMode.NONE
            }
        }

        private fun ensureFts(db: SupportSQLiteDatabase): FtsMode {
            val mode = detectFtsSupport(db)
            if (mode == FtsMode.NONE) return FtsMode.NONE

            return runCatching {
                if (mode == FtsMode.FTS5) {
                    db.execSQL(
                        """
                        CREATE VIRTUAL TABLE IF NOT EXISTS memory_fts
                        USING fts5(
                            id UNINDEXED,
                            content,
                            category,
                            source,
                            tokenize='unicode61'
                        )
                        """.trimIndent()
                    )
                } else {
                    db.execSQL(
                        """
                        CREATE VIRTUAL TABLE IF NOT EXISTS memory_fts
                        USING fts4(
                            id,
                            content,
                            category,
                            source,
                            notindexed=id,
                            tokenize=unicode61
                        )
                        """.trimIndent()
                    )
                }
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS memories_ai AFTER INSERT ON memories BEGIN
                        DELETE FROM memory_fts WHERE id = new.id;
                        INSERT INTO memory_fts(id, content, category, source)
                        VALUES (new.id, new.content, new.category, new.source);
                    END
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS memories_ad AFTER DELETE ON memories BEGIN
                        DELETE FROM memory_fts WHERE id = old.id;
                    END
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS memories_au AFTER UPDATE ON memories BEGIN
                        DELETE FROM memory_fts WHERE id = old.id;
                        INSERT INTO memory_fts(id, content, category, source)
                        VALUES (new.id, new.content, new.category, new.source);
                    END
                    """.trimIndent()
                )
                mode
            }.getOrDefault(FtsMode.NONE)
        }
    }
}
