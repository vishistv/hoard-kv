package dev.vishistv.hoard

/**
 * A committed write observed through [Hoard.changes].
 *
 * [value] is null when the key was deleted.
 */
public data class Change(val key: String, val value: ByteArray?) {

    // The generated equals would compare byte arrays by identity, which is never what a caller means here.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Change) return false
        return key == other.key && value.contentEquals(other.value)
    }

    override fun hashCode(): Int = 31 * key.hashCode() + value.contentHashCode()
}
