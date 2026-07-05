package dev.vishistv.hoard

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HoardConcurrencyTest {

    @TempDir
    lateinit var directory: File

    private val failures = CopyOnWriteArrayList<Throwable>()

    @Test
    fun `eight readers keep working while a writer rotates and compacts`() {
        val options = HoardOptions(maxSegmentBytes = 8 * 1024, autoCompactDeadRatio = 0.5)
        val keys = (0 until 100).map { "key-$it" }
        val expected = HashMap<String, ByteArray>()
        val writing = AtomicBoolean(true)

        Hoard.open(directory, options).use { hoard ->
            val readers = (0 until 8).map { seed -> reader(hoard, keys, writing, seed) }
            try {
                repeat(10_000) { round ->
                    val key = keys[round % keys.size]
                    val value = "value-$round".toByteArray()
                    hoard.put(key, value)
                    expected[key] = value
                }
            } finally {
                writing.set(false)
                readers.forEach { it.join() }
            }

            assertNoFailures()
            for ((key, value) in expected) {
                assertContentEquals(value, hoard.get(key), "wrong value for $key")
            }
            assertEquals(keys.size, hoard.size)
        }

        Hoard.open(directory, options).use { hoard ->
            assertEquals(keys.size, hoard.size)
            for ((key, value) in expected) {
                assertContentEquals(value, hoard.get(key), "wrong value for $key after a reopen")
            }
        }
    }

    @Test
    fun `a key rewritten while compaction runs keeps its newer record`() {
        val options = HoardOptions(maxSegmentBytes = 4 * 1024, autoCompactDeadRatio = null)
        val expected = HashMap<String, ByteArray>()

        Hoard.open(directory, options).use { hoard ->
            repeat(500) { hoard.put("key-${it % 50}", "initial-$it".toByteArray()) }

            val compactor = thread(name = "compactor") {
                try {
                    repeat(20) { hoard.compact() }
                } catch (t: Throwable) {
                    failures += t
                }
            }
            repeat(5_000) { round ->
                val key = "key-${round % 50}"
                val value = "updated-$round".toByteArray()
                hoard.put(key, value)
                expected[key] = value
            }
            compactor.join()

            assertNoFailures()
            for ((key, value) in expected) {
                assertContentEquals(value, hoard.get(key), "wrong value for $key")
            }
        }

        Hoard.open(directory, options).use { hoard ->
            assertEquals(50, hoard.size)
            for ((key, value) in expected) {
                assertContentEquals(value, hoard.get(key), "wrong value for $key after a reopen")
            }
        }
    }

    private fun reader(hoard: Hoard, keys: List<String>, writing: AtomicBoolean, seed: Int): Thread =
        thread(name = "reader-$seed") {
            val random = Random(seed)
            try {
                while (writing.get()) {
                    val value = hoard.get(keys[random.nextInt(keys.size)])
                    if (value != null && !String(value).startsWith("value-")) {
                        failures += AssertionError("read a value that was never written: ${String(value)}")
                    }
                    hoard.keys("key-1")
                }
            } catch (t: Throwable) {
                failures += t
            }
        }

    private fun assertNoFailures() {
        assertTrue(failures.isEmpty(), "background threads failed: ${failures.joinToString("\n")}")
    }
}
