package dev.vishistv.hoard

/**
 * The newest record for one key inside one segment.
 *
 * Produced by scanning a segment and by reading a hint file, and consumed by recovery and by hint writing.
 * [keyLength] is the UTF-8 byte length, which is what the record header stores.
 */
internal data class IndexEntry(
    val key: String,
    val keyLength: Int,
    val timestamp: Long,
    val offset: Long,
    val valueLength: Int,
    val tombstone: Boolean,
)
