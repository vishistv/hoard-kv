package dev.vishistv.hoard

/** How often Hoard asks the operating system to flush the active segment to the storage device. */
public enum class SyncMode {
    /** Never force. Writes survive a process crash because they are already in the page cache, but not a power cut. */
    Never,

    /** Force when a segment is sealed and when the store is closed. The default trade off. */
    OnRotate,

    /** Force after every committed write. Slowest, and the only mode that survives a power cut mid run. */
    EveryWrite,
}
