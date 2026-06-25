package dev.vishistv.hoard

import java.io.DataInput
import java.io.DataOutput
import java.nio.ByteBuffer
import java.util.zip.CRC32

/**
 * The on disk byte layout. Every integer is big endian.
 *
 * A log record is `crc32 4, timestamp 8, flags 1, keyLen 2, valueLen 4, key, value`, where the checksum
 * covers every byte that follows it.
 *
 * A hint entry is `timestamp 8, keyLen 2, valueLen 4, offset 8, key`. There is no room for a flags byte,
 * so a valueLen of [TOMBSTONE_VALUE_LENGTH] marks a deleted key. A hint has to carry tombstones, otherwise
 * rebuilding a key directory from hints alone would resurrect deleted keys.
 */
internal object RecordCodec {

    const val HEADER_BYTES: Int = 19
    const val HINT_HEADER_BYTES: Int = 22
    const val MAX_KEY_BYTES: Int = 65535
    const val TOMBSTONE_VALUE_LENGTH: Int = -1

    const val FLAG_NONE: Int = 0x00
    const val FLAG_TOMBSTONE: Int = 0x01
    const val FLAG_BATCH_MEMBER: Int = 0x02
    const val FLAG_BATCH_COMMIT: Int = 0x04

    private const val CHECKSUM_BYTES = 4
    private const val FLAGS_INDEX = 12

    fun recordSize(keyLength: Int, valueLength: Int): Int = HEADER_BYTES + keyLength + valueLength

    fun hintEntrySize(keyLength: Int): Int = HINT_HEADER_BYTES + keyLength

    fun encodeRecord(timestamp: Long, flags: Int, key: ByteArray, value: ByteArray): ByteArray {
        val record = ByteArray(recordSize(key.size, value.size))
        val buffer = ByteBuffer.wrap(record)
        buffer.position(CHECKSUM_BYTES)
        buffer.putLong(timestamp)
        buffer.put(flags.toByte())
        buffer.putShort(key.size.toShort())
        buffer.putInt(value.size)
        buffer.put(key)
        buffer.put(value)
        buffer.putInt(0, checksum(record, CHECKSUM_BYTES, record.size - CHECKSUM_BYTES))
        return record
    }

    fun readHeader(source: ByteArray, offset: Int = 0): RecordHeader {
        val buffer = ByteBuffer.wrap(source, offset, HEADER_BYTES)
        val checksum = buffer.int
        val timestamp = buffer.long
        val flags = buffer.get().toInt() and 0xFF
        val keyLength = buffer.short.toInt() and 0xFFFF
        val valueLength = buffer.int
        return RecordHeader(checksum, timestamp, flags, keyLength, valueLength)
    }

    /** Replaces the flags of an encoded record and refreshes its checksum. */
    fun rewriteFlags(record: ByteArray, flags: Int) {
        record[FLAGS_INDEX] = flags.toByte()
        ByteBuffer.wrap(record).putInt(0, checksum(record, CHECKSUM_BYTES, record.size - CHECKSUM_BYTES))
    }

    fun verify(record: ByteArray): Boolean =
        readHeader(record).checksum == checksum(record, CHECKSUM_BYTES, record.size - CHECKSUM_BYTES)

    fun checksum(source: ByteArray, offset: Int, length: Int): Int {
        val crc = CRC32()
        crc.update(source, offset, length)
        return crc.value.toInt()
    }

    fun checksum(header: ByteArray, payload: ByteArray, payloadLength: Int): Int {
        val crc = CRC32()
        crc.update(header, CHECKSUM_BYTES, HEADER_BYTES - CHECKSUM_BYTES)
        crc.update(payload, 0, payloadLength)
        return crc.value.toInt()
    }

    fun writeHintEntry(sink: DataOutput, entry: IndexEntry, key: ByteArray) {
        sink.writeLong(entry.timestamp)
        sink.writeShort(key.size)
        sink.writeInt(if (entry.tombstone) TOMBSTONE_VALUE_LENGTH else entry.valueLength)
        sink.writeLong(entry.offset)
        sink.write(key)
    }

    fun readHintEntry(source: DataInput): IndexEntry {
        val timestamp = source.readLong()
        val keyLength = source.readUnsignedShort()
        val valueLength = source.readInt()
        val offset = source.readLong()
        val key = ByteArray(keyLength)
        source.readFully(key)
        val tombstone = valueLength == TOMBSTONE_VALUE_LENGTH
        return IndexEntry(
            key = String(key, Charsets.UTF_8),
            keyLength = keyLength,
            timestamp = timestamp,
            offset = offset,
            valueLength = if (tombstone) 0 else valueLength,
            tombstone = tombstone,
        )
    }
}

internal data class RecordHeader(
    val checksum: Int,
    val timestamp: Long,
    val flags: Int,
    val keyLength: Int,
    val valueLength: Int,
) {
    val tombstone: Boolean get() = flags and RecordCodec.FLAG_TOMBSTONE != 0
    val batchMember: Boolean get() = flags and RecordCodec.FLAG_BATCH_MEMBER != 0
    val batchCommit: Boolean get() = flags and RecordCodec.FLAG_BATCH_COMMIT != 0
}
