package dev.vishistv.hoard

import java.io.File
import java.io.RandomAccessFile
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HoardRecoveryTest {

    @TempDir
    lateinit var directory: File

    private val events = mutableListOf<RecoveryEvent>()
    private val watched = HoardOptions(onRecovery = events::add)

    @Test
    fun `a half written record is cut off and everything before it survives`() {
        Hoard.open(directory).use { hoard ->
            hoard.put("first", "one".toByteArray())
            hoard.put("second", "two".toByteArray())
        }
        val intactBytes = segment().length()
        appendBytes(RecordCodec.encodeRecord(1L, RecordCodec.FLAG_NONE, "torn".toByteArray(), ByteArray(64)).copyOf(12))

        Hoard.open(directory, watched).use { hoard ->
            assertContentEquals("one".toByteArray(), hoard.get("first"))
            assertContentEquals("two".toByteArray(), hoard.get("second"))
            assertEquals(2, hoard.size)
        }

        assertEquals(listOf<RecoveryEvent>(RecoveryEvent.TruncatedTail(segment = 1, droppedBytes = 12)), events)
        assertEquals(intactBytes, segment().length())
    }

    @Test
    fun `a record whose payload never landed is cut off`() {
        Hoard.open(directory).use { hoard -> hoard.put("first", "one".toByteArray()) }
        val intactBytes = segment().length()
        val record = RecordCodec.encodeRecord(1L, RecordCodec.FLAG_NONE, "torn".toByteArray(), ByteArray(64))
        appendBytes(record.copyOf(RecordCodec.HEADER_BYTES + 10))

        Hoard.open(directory, watched).use { hoard ->
            assertContentEquals("one".toByteArray(), hoard.get("first"))
            assertNull(hoard.get("torn"))
        }

        assertEquals(1, events.size)
        assertEquals(RecoveryEvent.TruncatedTail(1, RecordCodec.HEADER_BYTES + 10L), events.single())
        assertEquals(intactBytes, segment().length())
    }

    @Test
    fun `a flipped byte stops the scan at the record it damaged`() {
        Hoard.open(directory).use { hoard ->
            repeat(5) { hoard.put("k$it", "value-$it".toByteArray()) }
        }
        val recordBytes = RecordCodec.recordSize(2, "value-0".toByteArray().size)
        flipByte(offset = recordBytes * 2L + RecordCodec.HEADER_BYTES + 3)

        Hoard.open(directory, watched).use { hoard ->
            assertEquals(2, hoard.size)
            assertContentEquals("value-0".toByteArray(), hoard.get("k0"))
            assertContentEquals("value-1".toByteArray(), hoard.get("k1"))
            assertNull(hoard.get("k2"))
            assertNull(hoard.get("k4"))
        }

        assertEquals(RecoveryEvent.TruncatedTail(1, recordBytes * 3L), events.single())
        assertEquals(recordBytes * 2L, segment().length())
    }

    @Test
    fun `sealed segments load from their hint file without being scanned`() {
        val options = HoardOptions(maxSegmentBytes = 256, autoCompactDeadRatio = null, onRecovery = events::add)
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put("key-$it", "value-$it".toByteArray()) }
        }

        Hoard.open(directory, options).use { hoard ->
            assertEquals(20, hoard.size)
            assertContentEquals("value-13".toByteArray(), hoard.get("key-13"))
        }

        assertTrue(events.isEmpty(), "expected no repair work, got $events")
    }

    @Test
    fun `a missing hint file is rebuilt from the segment`() {
        val options = HoardOptions(maxSegmentBytes = 256, autoCompactDeadRatio = null, onRecovery = events::add)
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put("key-$it", "value-$it".toByteArray()) }
        }
        assertTrue(File(directory, "000002.hint").delete())

        Hoard.open(directory, options).use { hoard ->
            assertEquals(20, hoard.size)
            assertContentEquals("value-6".toByteArray(), hoard.get("key-6"))
        }

        assertEquals(listOf<RecoveryEvent>(RecoveryEvent.HintRebuilt(2)), events)
        assertTrue(File(directory, "000002.hint").isFile)
    }

    @Test
    fun `a truncated hint file is rebuilt rather than trusted`() {
        val options = HoardOptions(maxSegmentBytes = 256, autoCompactDeadRatio = null, onRecovery = events::add)
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put("key-$it", "value-$it".toByteArray()) }
        }
        val hint = File(directory, "000002.hint")
        assertTrue(hint.isFile)
        RandomAccessFile(hint, "rw").use { it.setLength(hint.length() - 3) }

        Hoard.open(directory, options).use { hoard ->
            assertEquals(20, hoard.size)
            assertContentEquals("value-12".toByteArray(), hoard.get("key-12"))
        }

        assertEquals(listOf<RecoveryEvent>(RecoveryEvent.HintRebuilt(2)), events)
    }

    @Test
    fun `a hint file that points outside its segment is rebuilt`() {
        val options = HoardOptions(maxSegmentBytes = 256, autoCompactDeadRatio = null, onRecovery = events::add)
        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put("key-$it", "value-$it".toByteArray()) }
        }
        // The offset field of the first entry sits 14 bytes into the file.
        RandomAccessFile(File(directory, "000001.hint"), "rw").use { file ->
            file.seek(14)
            file.writeLong(1L shl 40)
        }

        Hoard.open(directory, options).use { hoard ->
            assertEquals(20, hoard.size)
        }

        assertEquals(listOf<RecoveryEvent>(RecoveryEvent.HintRebuilt(1)), events)
    }

    @Test
    fun `an empty directory opens as an empty store`() {
        Hoard.open(directory, watched).use { hoard ->
            assertEquals(0, hoard.size)
            assertTrue(hoard.keys().isEmpty())
        }

        assertTrue(events.isEmpty())
        assertTrue(File(directory, "000001.log").isFile)
    }

    private fun segment() = File(directory, "000001.log")

    private fun appendBytes(bytes: ByteArray) {
        RandomAccessFile(segment(), "rw").use { file ->
            file.seek(file.length())
            file.write(bytes)
        }
    }

    private fun flipByte(offset: Long) {
        RandomAccessFile(segment(), "rw").use { file ->
            file.seek(offset)
            val original = file.readByte()
            file.seek(offset)
            file.writeByte(original.toInt() xor 0xFF)
        }
    }
}
