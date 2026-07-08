package dev.vishistv.hoard

import java.nio.ByteBuffer

/** The value of [key] decoded as UTF-8, or null when the key is absent. */
public fun Hoard.getString(key: String): String? = get(key)?.toString(Charsets.UTF_8)

/** Stores [value] as UTF-8 bytes. */
public fun Hoard.putString(key: String, value: String) {
    put(key, value.toByteArray(Charsets.UTF_8))
}

/**
 * The value of [key] read as eight big endian bytes, or null when the key is absent.
 *
 * @throws HoardException if the stored value is not exactly eight bytes long.
 */
public fun Hoard.getLong(key: String): Long? {
    val bytes = get(key) ?: return null
    if (bytes.size != Long.SIZE_BYTES) {
        throw HoardException("$key holds ${bytes.size} bytes, which is not a long")
    }
    return ByteBuffer.wrap(bytes).long
}

/** Stores [value] as eight big endian bytes. */
public fun Hoard.putLong(key: String, value: Long) {
    put(key, ByteBuffer.allocate(Long.SIZE_BYTES).putLong(value).array())
}
