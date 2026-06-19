package dev.vishistv.hoard

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream

private const val READ_BUFFER_BYTES = 64 * 1024
private const val INITIAL_PAYLOAD_BYTES = 4 * 1024
private const val MAX_RECORD_BYTES = Int.MAX_VALUE.toLong()

/** What reading one segment front to back turned up. */
internal class SegmentScan(
    /** Newest entry per key, in the order the winning records appear in the file. */
    val entries: LinkedHashMap<String, IndexEntry>,
    /** Offset the file should be cut back to. Equal to the file length when nothing was wrong. */
    val validBytes: Long,
    /** Batch members that never reached their commit record. */
    val discardedBatchRecords: Int,
    /** True when a record was partial or failed its checksum. */
    val corrupt: Boolean,
)

/**
 * Reads every record in [file], verifying checksums as it goes.
 *
 * Batch members are held back until their commit record arrives, so a batch cut short by a crash
 * contributes nothing and the file is cut back to where that batch began.
 */
internal fun scanSegment(file: File): SegmentScan {
    val fileBytes = file.length()
    val entries = LinkedHashMap<String, IndexEntry>()
    val pending = ArrayList<IndexEntry>()
    val header = ByteArray(RecordCodec.HEADER_BYTES)
    var payload = ByteArray(INITIAL_PAYLOAD_BYTES)
    var pendingStart = 0L
    var position = 0L
    var validBytes = 0L
    var corrupt = false

    DataInputStream(BufferedInputStream(FileInputStream(file), READ_BUFFER_BYTES)).use { source ->
        while (position < fileBytes) {
            if (fileBytes - position < RecordCodec.HEADER_BYTES) {
                corrupt = true
                break
            }
            source.readFully(header)
            val record = RecordCodec.readHeader(header)
            val recordBytes = RecordCodec.HEADER_BYTES + record.keyLength.toLong() + record.valueLength
            if (record.valueLength < 0 || recordBytes > MAX_RECORD_BYTES || position + recordBytes > fileBytes) {
                corrupt = true
                break
            }
            val payloadBytes = (recordBytes - RecordCodec.HEADER_BYTES).toInt()
            if (payload.size < payloadBytes) {
                payload = ByteArray(payloadBytes)
            }
            source.readFully(payload, 0, payloadBytes)
            if (RecordCodec.checksum(header, payload, payloadBytes) != record.checksum) {
                corrupt = true
                break
            }

            if (record.batchCommit) {
                for (member in pending) {
                    entries[member.key] = member
                }
                pending.clear()
                validBytes = position + recordBytes
            } else {
                val entry = IndexEntry(
                    key = String(payload, 0, record.keyLength, Charsets.UTF_8),
                    keyLength = record.keyLength,
                    timestamp = record.timestamp,
                    offset = position,
                    valueLength = record.valueLength,
                    tombstone = record.tombstone,
                )
                if (record.batchMember) {
                    if (pending.isEmpty()) {
                        pendingStart = position
                    }
                    pending += entry
                } else {
                    entries[entry.key] = entry
                    validBytes = position + recordBytes
                }
            }
            position += recordBytes
        }
    }

    return SegmentScan(
        entries = entries,
        validBytes = if (pending.isEmpty()) validBytes else pendingStart,
        discardedBatchRecords = pending.size,
        corrupt = corrupt,
    )
}
