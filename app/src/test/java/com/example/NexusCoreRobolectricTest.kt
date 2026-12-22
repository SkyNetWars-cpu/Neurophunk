package com.example

import com.example.data.db.ChatMessageEntity
import com.example.data.db.NexusDatabase
import com.example.data.repository.WorkstationRepository
import com.example.domain.engine.BinaryAnalyzerEngine
import com.example.domain.engine.ContextEngine
import com.example.domain.engine.GgufParser
import com.example.domain.engine.ModelRouter
import com.example.domain.engine.RoutingTarget
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NexusCoreRobolectricTest {

    @Test
    fun `gguf parser validates minimal v3 header and rejects invalid magic`() {
        val bad = GgufParser.parseBytes("NOPE12345678".toByteArray())
        assertFalse(bad.isValid)

        val buf = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0x46554747) // GGUF
        buf.putInt(3)          // version 3
        buf.putLong(42L)       // tensor count
        buf.putLong(1L)        // kv count
        val key = "general.architecture".toByteArray(Charsets.UTF_8)
        buf.putLong(key.size.toLong())
        buf.put(key)
        buf.putInt(8)          // STRING type
        val valBytes = "llama".toByteArray(Charsets.UTF_8)
        buf.putLong(valBytes.size.toLong())
        buf.put(valBytes)

        val parsed = GgufParser.parseBytes(buf.array())
        assertTrue(parsed.isValid)
        assertEquals(3, parsed.version)
        assertEquals(42L, parsed.tensorCount)
        assertEquals("llama", parsed.architecture)
    }

    @Test
    fun `binary analyzer computes entropy detects signature and diffs bytes`() {
        val zeros = ByteArray(64)
        assertEquals(0.0, BinaryAnalyzerEngine.shannonEntropy(zeros), 0.001)

        val ggufMagic = byteArrayOf(0x47, 0x47, 0x55, 0x46, 0x03, 0x00, 0x00, 0x00)
        assertEquals("GGUF Model", BinaryAnalyzerEngine.detectSignature(ggufMagic))

        val diff = BinaryAnalyzerEngine.diffBinaries(byteArrayOf(1, 2, 3), byteArrayOf(1, 9, 3))
        assertTrue(diff.contains("000001: 02 -> 09"))
    }

    @Test
    fun `context engine compresses old messages without losing source references`() {
        val messages = (1..10).map { i ->
            ChatMessageEntity(
                id = "m$i",
                sessionId = "s1",
                role = if (i % 2 == 1) "user" else "assistant",
                content = if (i == 1) "Цель: разобрать бинарный формат .bin" else "Сообщение номер $i с фактом offset 0x10",
            )
        }
        val plan = ContextEngine.buildCompressionPlan("s1", messages, keepRecentCount = 4)
        assertNotNull(plan)
        val (summary, archivedIds) = plan!!
        assertEquals(6, archivedIds.size)
        assertEquals(6, summary.compressedMessageCount)
        assertTrue(summary.sourceMessageIds.contains("m1"))
        assertTrue(summary.goal.contains("бинарный"))
    }

    @Test
    fun `model router routes deterministic and binary tasks away from llm`() {
        assertEquals(RoutingTarget.WEB_ENGINE, ModelRouter.route("Открой https://kotlinlang.org"))
        assertEquals(RoutingTarget.BINARY_ANALYZER, ModelRouter.route("Проверь энтропию и offset в data.bin"))
        assertEquals(RoutingTarget.DETERMINISTIC_TOOL, ModelRouter.route("Найди в памяти координаты"))
    }

    @Test
    fun `room repository persists memories and supports search and archiving`() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val db = NexusDatabase.create(context, inMemory = true)
        val repo = WorkstationRepository(db)

        val saved = repo.remember(
            content = "Координаты коллизии в FlatOut хранятся в формате Y-up",
            category = "technical",
            source = "unit_test",
            status = "verified",
        )
        val found = repo.searchMemoryFts("FlatOut")
        assertTrue(found.any { it.id == saved.id })

        repo.archiveMemory(saved.id)
        val activeAfterArchive = repo.searchMemoryFts("FlatOut", includeArchived = false)
        assertTrue(activeAfterArchive.isEmpty())

        val withArchive = repo.searchMemoryFts("FlatOut", includeArchived = true)
        assertEquals(1, withArchive.size)

        db.close()
    }
}
