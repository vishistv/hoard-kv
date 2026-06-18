package dev.vishistv.hoard

/**
 * A snapshot of the store taken by [Hoard.stats].
 *
 * @property liveKeys number of keys currently readable.
 * @property segments number of segment files, including the active one.
 * @property liveBytes bytes held by records the key directory still points at.
 * @property deadBytes bytes held by overwritten records, tombstones, and batch bookkeeping.
 * @property activeSegmentBytes current size of the segment that writes append to.
 */
public data class HoardStats(
    val liveKeys: Int,
    val segments: Int,
    val liveBytes: Long,
    val deadBytes: Long,
    val activeSegmentBytes: Long,
)
