package dev.vishistv.hoard

import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HoardTest {

    @TempDir
    lateinit var directory: File

    @Test
    fun `a stored value comes back byte for byte`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("planet", "saturn".toByteArray())

            assertContentEquals("saturn".toByteArray(), hoard.get("planet"))
        }
    }

    @Test
    fun `a missing key reads as null`() {
        Hoard.open(directory).use { hoard ->
            assertNull(hoard.get("nothing"))
        }
    }

    @Test
    fun `writing a key again replaces the value`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("planet", "saturn".toByteArray())
            hoard.put("planet", "jupiter".toByteArray())

            assertContentEquals("jupiter".toByteArray(), hoard.get("planet"))
            assertEquals(1, hoard.size)
        }
    }

    @Test
    fun `delete removes the key and reports whether it was there`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("planet", "saturn".toByteArray())

            assertTrue(hoard.delete("planet"))
            assertFalse(hoard.delete("planet"))
            assertNull(hoard.get("planet"))
            assertEquals(0, hoard.size)
        }
    }

    @Test
    fun `contains follows writes and deletes`() {
        Hoard.open(directory).use { hoard ->
            assertFalse("planet" in hoard)

            hoard.put("planet", "saturn".toByteArray())
            assertTrue("planet" in hoard)

            hoard.delete("planet")
            assertFalse("planet" in hoard)
        }
    }

    @Test
    fun `keys can be filtered by prefix`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("user:ada", ByteArray(1))
            hoard.put("user:grace", ByteArray(1))
            hoard.put("session:1", ByteArray(1))

            assertEquals(listOf("user:ada", "user:grace"), hoard.keys("user:").sorted())
            assertEquals(3, hoard.keys().size)
            assertTrue(hoard.keys("missing").isEmpty())
        }
    }

    @Test
    fun `an empty value is stored and read back`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("empty", ByteArray(0))

            assertContentEquals(ByteArray(0), hoard.get("empty"))
            assertTrue("empty" in hoard)
        }
    }

    @Test
    fun `data survives a reopen`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("planet", "saturn".toByteArray())
            hoard.put("moon", "titan".toByteArray())
        }

        Hoard.open(directory).use { hoard ->
            assertContentEquals("saturn".toByteArray(), hoard.get("planet"))
            assertContentEquals("titan".toByteArray(), hoard.get("moon"))
            assertEquals(2, hoard.size)
        }
    }

    @Test
    fun `the newest write wins after a reopen`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("planet", "saturn".toByteArray())
            hoard.put("planet", "jupiter".toByteArray())
        }

        Hoard.open(directory).use { hoard ->
            assertContentEquals("jupiter".toByteArray(), hoard.get("planet"))
            assertEquals(1, hoard.size)
        }
    }

    @Test
    fun `a delete survives a reopen`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("planet", "saturn".toByteArray())
            hoard.delete("planet")
        }

        Hoard.open(directory).use { hoard ->
            assertNull(hoard.get("planet"))
            assertEquals(0, hoard.size)
        }
    }

    @Test
    fun `a value written after a delete comes back`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("planet", "saturn".toByteArray())
            hoard.delete("planet")
            hoard.put("planet", "neptune".toByteArray())
        }

        Hoard.open(directory).use { hoard ->
            assertContentEquals("neptune".toByteArray(), hoard.get("planet"))
        }
    }

    @Test
    fun `an empty key is rejected`() {
        Hoard.open(directory).use { hoard ->
            assertFailsWith<HoardException> { hoard.put("", ByteArray(1)) }
            assertFailsWith<HoardException> { hoard.get("") }
            assertFailsWith<HoardException> { hoard.delete("") }
            assertFailsWith<HoardException> { "" in hoard }
        }
    }

    @Test
    fun `a key over the length limit is rejected`() {
        Hoard.open(directory).use { hoard ->
            val tooLong = "k".repeat(RecordCodec.MAX_KEY_BYTES + 1)
            val longest = "k".repeat(RecordCodec.MAX_KEY_BYTES)

            assertFailsWith<HoardException> { hoard.put(tooLong, ByteArray(1)) }

            hoard.put(longest, "fits".toByteArray())
            assertContentEquals("fits".toByteArray(), hoard.get(longest))
        }
    }

    @Test
    fun `the key limit counts utf-8 bytes rather than characters`() {
        Hoard.open(directory).use { hoard ->
            val threeBytesPerCharacter = "あ".repeat(RecordCodec.MAX_KEY_BYTES / 3 + 1)

            assertFailsWith<HoardException> { hoard.put(threeBytesPerCharacter, ByteArray(1)) }
        }
    }

    @Test
    fun `an eight megabyte value round trips`() {
        val value = ByteArray(8 * 1024 * 1024) { (it % 251).toByte() }

        Hoard.open(directory).use { hoard -> hoard.put("blob", value) }

        Hoard.open(directory).use { hoard ->
            assertContentEquals(value, hoard.get("blob"))
        }
    }

    @Test
    fun `opening the same directory twice fails`() {
        Hoard.open(directory).use {
            assertFailsWith<HoardException> { Hoard.open(directory) }
        }
    }

    @Test
    fun `the directory can be reopened after a close`() {
        Hoard.open(directory).use { it.put("planet", "saturn".toByteArray()) }

        Hoard.open(directory).use { hoard ->
            assertContentEquals("saturn".toByteArray(), hoard.get("planet"))
        }
    }

    @Test
    fun `a closed store rejects further work`() {
        val hoard = Hoard.open(directory)
        hoard.put("planet", "saturn".toByteArray())
        hoard.close()
        hoard.close()

        assertFailsWith<HoardException> { hoard.get("planet") }
        assertFailsWith<HoardException> { hoard.put("moon", ByteArray(1)) }
        assertFailsWith<HoardException> { hoard.stats() }
    }

    @Test
    fun `opening creates the directory when it is missing`() {
        val nested = File(directory, "one/two")

        Hoard.open(nested).use { hoard ->
            hoard.put("planet", "saturn".toByteArray())
            assertTrue(nested.isDirectory)
        }
    }

    @Test
    fun `stats account for live and dead bytes`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("a", "one".toByteArray())
            val first = hoard.stats()
            assertEquals(1, first.liveKeys)
            assertEquals(1, first.segments)
            assertEquals(RecordCodec.recordSize(1, 3).toLong(), first.liveBytes)
            assertEquals(0L, first.deadBytes)

            hoard.put("a", "three".toByteArray())
            val second = hoard.stats()
            assertEquals(RecordCodec.recordSize(1, 5).toLong(), second.liveBytes)
            assertEquals(RecordCodec.recordSize(1, 3).toLong(), second.deadBytes)
            assertEquals(second.liveBytes + second.deadBytes, second.activeSegmentBytes)
        }
    }

    @Test
    fun `a delete leaves the old record and its tombstone as dead bytes`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("a", "one".toByteArray())
            hoard.delete("a")

            val stats = hoard.stats()
            assertEquals(0, stats.liveKeys)
            assertEquals(0L, stats.liveBytes)
            assertEquals(RecordCodec.recordSize(1, 3) + RecordCodec.recordSize(1, 0).toLong(), stats.deadBytes)
        }
    }
}
