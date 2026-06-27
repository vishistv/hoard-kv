package dev.vishistv.hoard

import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HoardRotationTest {

    @TempDir
    lateinit var directory: File

    private val options = HoardOptions(maxSegmentBytes = 256, autoCompactDeadRatio = null)

    @Test
    fun `filling the active segment starts a new numbered one`() {
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put("key-$it", ByteArray(32)) }

            assertTrue(hoard.stats().segments > 1)
        }

        assertEquals((1..5).map { "00000$it.log" }, logFiles())
    }

    @Test
    fun `sealing a segment writes its hint file and leaves the active one without`() {
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put("key-$it", ByteArray(32)) }
        }

        val sealed = logFiles().dropLast(1).map { it.removeSuffix(".log") + ".hint" }
        assertEquals(sealed, hintFiles())
        assertFalse(File(directory, "000005.hint").exists())
    }

    @Test
    fun `values written before a rotation stay readable`() {
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put("key-$it", "value-$it".toByteArray()) }

            repeat(20) {
                assertContentEquals("value-$it".toByteArray(), hoard.get("key-$it"))
            }
        }
    }

    @Test
    fun `a store spread over several segments reopens intact`() {
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put("key-$it", "value-$it".toByteArray()) }
            hoard.delete("key-3")
            hoard.put("key-7", "rewritten".toByteArray())
        }

        Hoard.open(directory, options).use { hoard ->
            assertEquals(19, hoard.size)
            assertContentEquals(null, hoard.get("key-3"))
            assertContentEquals("rewritten".toByteArray(), hoard.get("key-7"))
            assertContentEquals("value-11".toByteArray(), hoard.get("key-11"))
        }
    }

    @Test
    fun `a value larger than the segment limit is stored and rotates after itself`() {
        Hoard.open(directory, options).use { hoard ->
            hoard.put("small", ByteArray(4))
            hoard.put("large", ByteArray(1024))
            hoard.put("after", ByteArray(4))

            assertContentEquals(ByteArray(1024), hoard.get("large"))
            assertContentEquals(ByteArray(4), hoard.get("after"))
            assertEquals(RecordCodec.recordSize(5, 4).toLong(), hoard.stats().activeSegmentBytes)
        }

        assertEquals(listOf("000001.log", "000002.log"), logFiles())
    }

    @Test
    fun `numbering continues from where the previous session left off`() {
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put("key-$it", ByteArray(32)) }
        }

        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put("later-$it", ByteArray(32)) }
        }

        assertTrue(logFiles().contains("000007.log"))
        assertFalse(File(directory, "000001.log.tmp").exists())
    }

    private fun logFiles() = directory.list()!!.filter { it.endsWith(".log") }.sorted()

    private fun hintFiles() = directory.list()!!.filter { it.endsWith(".hint") }.sorted()
}
