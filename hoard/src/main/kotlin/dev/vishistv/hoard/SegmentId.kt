package dev.vishistv.hoard

/** Identifies one segment file. Ids start at 1 and only ever increase for the life of a directory. */
@JvmInline
internal value class SegmentId(val value: Int) : Comparable<SegmentId> {

    override fun compareTo(other: SegmentId): Int = value.compareTo(other.value)

    override fun toString(): String = value.toString()
}
