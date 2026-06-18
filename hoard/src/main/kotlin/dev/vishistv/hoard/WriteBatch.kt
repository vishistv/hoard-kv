package dev.vishistv.hoard

/**
 * Collects writes that must become visible together.
 *
 * A batch is only applied once [Hoard.batch] returns. Nothing in it is readable before that, and a crash
 * part way through leaves none of it behind.
 */
public interface WriteBatch {

    /** Stages [value] under [key]. The array is copied, so the caller may reuse it. */
    public fun put(key: String, value: ByteArray)

    /** Stages the removal of [key]. */
    public fun delete(key: String)
}
