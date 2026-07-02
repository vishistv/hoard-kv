package dev.vishistv.hoard

import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HoardCompactionTest {

    @TempDir
    lateinit var directory: File

    private val valueBytes = 28
    private val recordBytes = RecordCodec.recordSize(3, valueBytes)
    private val options = HoardOptions(maxSegmentBytes = recordBytes * 2L, autoCompactDeadRatio = null)

    @Test
    fun `compaction reclaims every dead byte and keeps the live values`() {
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put(key(it), value(it)) }
            repeat(10) { hoard.put(key(it), value(it + 100)) }

            val before = hoard.stats()
            assertEquals(0L, before.activeSegmentBytes)
            assertEquals(recordBytes * 10L, before.deadBytes)

            hoard.compact()

            val after = hoard.stats()
            assertEquals(0L, after.deadBytes)
            assertEquals(recordBytes * 20L, after.liveBytes)
            assertEquals(20, after.liveKeys)
            assertTrue(after.segments < before.segments)
            repeat(20) {
                assertContentEquals(if (it < 10) value(it + 100) else value(it), hoard.get(key(it)))
            }
        }
    }

    @Test
    fun `compaction drops tombstones and the records they hide`() {
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put(key(it), value(it)) }
            repeat(5) { hoard.delete(key(it)) }

            hoard.compact()

            assertEquals(15, hoard.stats().liveKeys)
            assertEquals(0L, hoard.stats().deadBytes)
        }

        Hoard.open(directory, options).use { hoard ->
            assertEquals(15, hoard.size)
            repeat(5) { assertNull(hoard.get(key(it))) }
            assertContentEquals(value(19), hoard.get(key(19)))
        }
    }

    @Test
    fun `the segments compaction retires are deleted along with their hints`() {
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put(key(it), value(it)) }
            val retired = files(".log").dropLast(1)

            hoard.compact()

            assertTrue(files(".log").none { it in retired }, "expected ${files(".log")} to share nothing with $retired")
            assertTrue(files(".hint").none { it.removeSuffix(".hint") + ".log" in retired })
        }
    }

    @Test
    fun `a compacted store reopens from hints alone`() {
        val events = mutableListOf<RecoveryEvent>()
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put(key(it), value(it)) }
            repeat(20) { hoard.put(key(it), value(it + 100)) }
            hoard.compact()
        }

        Hoard.open(directory, options.copy(onRecovery = events::add)).use { hoard ->
            assertEquals(20, hoard.size)
            repeat(20) { assertContentEquals(value(it + 100), hoard.get(key(it))) }
        }

        assertTrue(events.isEmpty(), "expected no repair work, got $events")
    }

    @Test
    fun `compaction leaves the active segment where it is`() {
        Hoard.open(directory, options).use { hoard ->
            repeat(5) { hoard.put(key(it), value(it)) }
            val activeBytes = hoard.stats().activeSegmentBytes
            assertTrue(activeBytes > 0L)

            hoard.compact()

            assertEquals(activeBytes, hoard.stats().activeSegmentBytes)
            assertContentEquals(value(4), hoard.get(key(4)))
        }
    }

    @Test
    fun `the segment that was active while compaction ran is hinted on the next open`() {
        val events = mutableListOf<RecoveryEvent>()
        Hoard.open(directory, options).use { hoard ->
            repeat(5) { hoard.put(key(it), value(it)) }
            hoard.compact()
        }

        Hoard.open(directory, options.copy(onRecovery = events::add)).use { hoard ->
            assertEquals(5, hoard.size)
            repeat(5) { assertContentEquals(value(it), hoard.get(key(it))) }
        }

        assertEquals(listOf<RecoveryEvent>(RecoveryEvent.HintRebuilt(3)), events)
    }

    @Test
    fun `an empty segment left behind by compaction is dropped on the next open`() {
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put(key(it), value(it)) }
            hoard.compact()
            assertEquals(0L, hoard.stats().activeSegmentBytes)
        }

        Hoard.open(directory, options).use { hoard ->
            assertEquals(20, hoard.size)
        }

        assertEquals(10, files(".log").size)
    }

    @Test
    fun `compacting a store that has only an active segment changes nothing`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("a", "one".toByteArray())
            val before = hoard.stats()

            hoard.compact()
            hoard.compact()

            assertEquals(before, hoard.stats())
        }
    }

    @Test
    fun `compacting twice in a row is harmless`() {
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put(key(it), value(it)) }

            hoard.compact()
            val once = hoard.stats()
            hoard.compact()

            assertEquals(once, hoard.stats())
            repeat(20) { assertContentEquals(value(it), hoard.get(key(it))) }
        }
    }

    @Test
    fun `a rotation past the dead ratio compacts without being asked`() {
        val automatic = options.copy(autoCompactDeadRatio = 0.5)
        Hoard.open(directory, automatic).use { hoard ->
            repeat(20) { hoard.put(key(0), value(it)) }

            val stats = hoard.stats()
            assertEquals(1, stats.liveKeys)
            assertEquals(0L, stats.deadBytes)
            assertEquals(2, stats.segments)
            assertContentEquals(value(19), hoard.get(key(0)))
        }
    }

    @Test
    fun `a null dead ratio leaves compaction to the caller`() {
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put(key(0), value(it)) }

            assertEquals(recordBytes * 19L, hoard.stats().deadBytes)
        }
    }

    private fun key(index: Int) = "k%02d".format(index)

    private fun value(seed: Int) = ByteArray(valueBytes) { (seed + it).toByte() }

    private fun files(suffix: String) = directory.list()!!.filter { it.endsWith(suffix) }.sorted()
}
