package dev.vishistv.hoard

/** Something [Hoard.open] had to repair while rebuilding the key directory. */
public sealed interface RecoveryEvent {

    /** A segment ended in a partial or corrupt record and was cut back to the last good offset. */
    public data class TruncatedTail(val segment: Int, val droppedBytes: Long) : RecoveryEvent

    /** A batch was interrupted before its commit record was written, so its members were dropped. */
    public data class DiscardedBatch(val segment: Int, val records: Int) : RecoveryEvent

    /** A sealed segment had no usable hint file, so it was scanned and a fresh hint was written. */
    public data class HintRebuilt(val segment: Int) : RecoveryEvent
}
