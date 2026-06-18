package dev.vishistv.hoard

/**
 * Tuning for a single store, passed to [Hoard.open].
 *
 * @property maxSegmentBytes size at which the active segment is sealed and a fresh one started.
 * @property syncMode how often the active segment is forced to the storage device.
 * @property autoCompactDeadRatio dead to total byte ratio above which sealing a segment also runs
 *   [Hoard.compact] on the calling thread, or null to compact only when asked.
 * @property onRecovery invoked once per [RecoveryEvent] while [Hoard.open] rebuilds the key directory.
 */
public data class HoardOptions(
    val maxSegmentBytes: Long = 64L * 1024 * 1024,
    val syncMode: SyncMode = SyncMode.OnRotate,
    val autoCompactDeadRatio: Double? = 0.5,
    val onRecovery: ((RecoveryEvent) -> Unit)? = null,
) {
    init {
        if (maxSegmentBytes <= 0L) {
            throw HoardException("maxSegmentBytes must be positive, was $maxSegmentBytes")
        }
        if (autoCompactDeadRatio != null && autoCompactDeadRatio !in 0.0..1.0) {
            throw HoardException("autoCompactDeadRatio must be in 0.0..1.0, was $autoCompactDeadRatio")
        }
    }
}
