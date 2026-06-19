package dev.vishistv.hoard

/** Where the newest record for one key lives. */
internal data class Location(
    val segment: SegmentId,
    val offset: Long,
    val keyLength: Int,
    val valueLength: Int,
    val timestamp: Long,
) {
    /** Offset of the value bytes, so a read never has to re-encode the key to find them. */
    val valueOffset: Long get() = offset + RecordCodec.HEADER_BYTES + keyLength

    val recordBytes: Int get() = RecordCodec.recordSize(keyLength, valueLength)
}
