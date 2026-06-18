package dev.vishistv.hoard

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class RecordCodecTest {

    private val key = "orbit".toByteArray()
    private val value = "cassini".toByteArray()

    @Test
    fun `encoded record starts with a checksum over everything that follows`() {
        val record = RecordCodec.encodeRecord(timestamp = 42L, flags = RecordCodec.FLAG_NONE, key = key, value = value)

        val header = RecordCodec.readHeader(record)
        val expected = RecordCodec.checksum(record, 4, record.size - 4)
        assertEquals(expected, header.checksum)
    }

    @Test
    fun `header round trips every field`() {
        val record = RecordCodec.encodeRecord(
            timestamp = 1_700_000_000_123L,
            flags = RecordCodec.FLAG_TOMBSTONE or RecordCodec.FLAG_BATCH_MEMBER,
            key = key,
            value = ByteArray(0),
        )

        val header = RecordCodec.readHeader(record)
        assertEquals(1_700_000_000_123L, header.timestamp)
        assertEquals(key.size, header.keyLength)
        assertEquals(0, header.valueLength)
        assertTrue(header.tombstone)
        assertTrue(header.batchMember)
        assertEquals(false, header.batchCommit)
    }

    @Test
    fun `record size covers header, key, and value`() {
        val record = RecordCodec.encodeRecord(1L, RecordCodec.FLAG_NONE, key, value)

        assertEquals(RecordCodec.HEADER_BYTES + key.size + value.size, record.size)
        assertEquals(record.size, RecordCodec.recordSize(key.size, value.size))
    }

    @Test
    fun `key and value bytes survive the round trip`() {
        val record = RecordCodec.encodeRecord(1L, RecordCodec.FLAG_NONE, key, value)
        val header = RecordCodec.readHeader(record)

        val keyStart = RecordCodec.HEADER_BYTES
        val valueStart = keyStart + header.keyLength
        assertContentEquals(key, record.copyOfRange(keyStart, valueStart))
        assertContentEquals(value, record.copyOfRange(valueStart, valueStart + header.valueLength))
    }

    @Test
    fun `flipping a byte in the payload breaks the checksum`() {
        val record = RecordCodec.encodeRecord(1L, RecordCodec.FLAG_NONE, key, value)
        record[record.size - 1] = (record[record.size - 1] + 1).toByte()

        val header = RecordCodec.readHeader(record)
        assertNotEquals(header.checksum, RecordCodec.checksum(record, 4, record.size - 4))
    }

    @Test
    fun `rewriting flags refreshes the checksum`() {
        val record = RecordCodec.encodeRecord(1L, RecordCodec.FLAG_BATCH_MEMBER, key, value)

        RecordCodec.rewriteFlags(record, RecordCodec.FLAG_NONE)

        val header = RecordCodec.readHeader(record)
        assertEquals(RecordCodec.FLAG_NONE, header.flags)
        assertEquals(RecordCodec.checksum(record, 4, record.size - 4), header.checksum)
    }

    @Test
    fun `split checksum matches the contiguous one`() {
        val record = RecordCodec.encodeRecord(7L, RecordCodec.FLAG_NONE, key, value)
        val header = record.copyOfRange(0, RecordCodec.HEADER_BYTES)
        val payload = record.copyOfRange(RecordCodec.HEADER_BYTES, record.size)

        assertEquals(
            RecordCodec.checksum(record, 4, record.size - 4),
            RecordCodec.checksum(header, payload, payload.size),
        )
    }

    @Test
    fun `hint entry round trips`() {
        val entry = IndexEntry(
            key = "orbit",
            keyLength = key.size,
            timestamp = 99L,
            offset = 512L,
            valueLength = value.size,
            tombstone = false,
        )

        assertEquals(entry, roundTrip(entry))
    }

    @Test
    fun `hint entry keeps tombstones`() {
        val entry = IndexEntry("orbit", key.size, 99L, 512L, valueLength = 0, tombstone = true)

        assertEquals(entry, roundTrip(entry))
    }

    @Test
    fun `hint entry size matches the bytes written`() {
        val entry = IndexEntry("orbit", key.size, 1L, 0L, 3, tombstone = false)
        val bytes = ByteArrayOutputStream()

        DataOutputStream(bytes).use { RecordCodec.writeHintEntry(it, entry, key) }

        assertEquals(RecordCodec.hintEntrySize(key.size), bytes.size())
    }

    private fun roundTrip(entry: IndexEntry): IndexEntry {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { RecordCodec.writeHintEntry(it, entry, entry.key.toByteArray()) }
        return DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { RecordCodec.readHintEntry(it) }
    }
}
