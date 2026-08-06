package dev.vishistv.hoard

import java.io.File
import java.io.RandomAccessFile
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HoardBatchTest {

    @TempDir
    lateinit var directory: File

    private val events = mutableListOf<RecoveryEvent>()

    @Test
    fun `every member of a batch is readable once it returns`() {
        Hoard.open(directory).use { hoard ->
            hoard.batch {
                put("a", "one".toByteArray())
                put("b", "two".toByteArray())
            }

            assertContentEquals("one".toByteArray(), hoard.get("a"))
            assertContentEquals("two".toByteArray(), hoard.get("b"))
            assertEquals(2, hoard.size)
        }
    }

    @Test
    fun `no member is readable before the batch commits`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("a", "before".toByteArray())

            hoard.batch {
                put("a", "after".toByteArray())
                put("b", "new".toByteArray())

                assertContentEquals("before".toByteArray(), hoard.get("a"))
                assertNull(hoard.get("b"))
            }

            assertContentEquals("after".toByteArray(), hoard.get("a"))
        }
    }

    @Test
    fun `a batch can mix puts and deletes`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("stale", "gone".toByteArray())

            hoard.batch {
                delete("stale")
                put("fresh", "here".toByteArray())
            }

            assertNull(hoard.get("stale"))
            assertContentEquals("here".toByteArray(), hoard.get("fresh"))
        }
    }

    @Test
    fun `a batch survives a reopen`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("stale", "gone".toByteArray())
            hoard.batch {
                delete("stale")
                put("fresh", "here".toByteArray())
                put("other", "there".toByteArray())
            }
        }

        Hoard.open(directory).use { hoard ->
            assertEquals(2, hoard.size)
            assertNull(hoard.get("stale"))
            assertContentEquals("here".toByteArray(), hoard.get("fresh"))
            assertContentEquals("there".toByteArray(), hoard.get("other"))
        }
    }

    @Test
    fun `a block that throws leaves the store and the log untouched`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("a", "one".toByteArray())
            val before = hoard.stats()

            assertFailsWith<IllegalStateException> {
                hoard.batch {
                    put("b", "two".toByteArray())
                    error("no good")
                }
            }

            assertNull(hoard.get("b"))
            assertContentEquals("one".toByteArray(), hoard.get("a"))
            assertEquals(before, hoard.stats())
        }
    }

    @Test
    fun `an empty batch writes nothing`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("a", "one".toByteArray())
            val before = hoard.stats()

            hoard.batch { }

            assertEquals(before, hoard.stats())
        }
    }

    @Test
    fun `the batch handle stops working once the block is done`() {
        Hoard.open(directory).use { hoard ->
            var escaped: WriteBatch? = null
            hoard.batch { escaped = this }

            assertFailsWith<HoardException> { escaped!!.put("a", ByteArray(1)) }
            assertFailsWith<HoardException> { escaped!!.delete("a") }
        }
    }

    @Test
    fun `writing straight to the store while a batch is open is rejected`() {
        Hoard.open(directory, HoardOptions(maxSegmentBytes = 120, autoCompactDeadRatio = null)).use { hoard ->
            assertFailsWith<HoardException> {
                hoard.batch {
                    put("a", ByteArray(40))
                    hoard.put("outside", ByteArray(40))
                }
            }
            assertFailsWith<HoardException> { hoard.batch { hoard.delete("a") } }
            assertFailsWith<HoardException> { hoard.batch { hoard.compact() } }
            assertFailsWith<HoardException> { hoard.batch { hoard.batch { } } }

            assertEquals(0, hoard.size)
            assertEquals(0L, hoard.stats().activeSegmentBytes)
        }
    }

    @Test
    fun `members left behind by a crash are discarded on reopen`() {
        Hoard.open(directory).use { hoard -> hoard.put("kept", "yes".toByteArray()) }
        val intactBytes = segment().length()
        appendMembers("lost-one", "lost-two")

        Hoard.open(directory, HoardOptions(onRecovery = events::add)).use { hoard ->
            assertEquals(1, hoard.size)
            assertContentEquals("yes".toByteArray(), hoard.get("kept"))
            assertNull(hoard.get("lost-one"))
            assertNull(hoard.get("lost-two"))
        }

        assertEquals(listOf<RecoveryEvent>(RecoveryEvent.DiscardedBatch(segment = 1, records = 2)), events)
        assertEquals(intactBytes, segment().length())
    }

    @Test
    fun `members followed by a commit record are applied on reopen`() {
        Hoard.open(directory).use { hoard -> hoard.put("kept", "yes".toByteArray()) }
        appendMembers("found-one", "found-two")
        appendRecord(RecordCodec.encodeRecord(9_000L, RecordCodec.FLAG_BATCH_COMMIT, ByteArray(0), ByteArray(0)))

        Hoard.open(directory, HoardOptions(onRecovery = events::add)).use { hoard ->
            assertEquals(3, hoard.size)
            assertContentEquals("v".toByteArray(), hoard.get("found-one"))
            assertContentEquals("v".toByteArray(), hoard.get("found-two"))
        }

        assertTrue(events.isEmpty(), "expected no repair work, got $events")
    }

    private fun segment() = File(directory, "000001.log")

    private fun appendMembers(vararg keys: String) {
        for (key in keys) {
            appendRecord(
                RecordCodec.encodeRecord(
                    timestamp = 9_000L,
                    flags = RecordCodec.FLAG_BATCH_MEMBER,
                    key = key.toByteArray(),
                    value = "v".toByteArray(),
                ),
            )
        }
    }

    private fun appendRecord(record: ByteArray) {
        RandomAccessFile(segment(), "rw").use { file ->
            file.seek(file.length())
            file.write(record)
        }
    }
}
