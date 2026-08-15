package dev.vishistv.hoard

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale

/**
 * One `NNNNNN.log` file.
 *
 * Every read is positional, so readers never share a cursor with each other or with the writer that is
 * appending to the same channel.
 */
internal class Segment private constructor(
    val id: SegmentId,
    val file: File,
    private val handle: RandomAccessFile,
) : Closeable {

    private val channel: FileChannel = handle.channel

    var endPosition: Long = handle.length()
        private set

    /** Appends [record] at the end of the file and returns the offset it landed at. */
    fun append(record: ByteArray): Long {
        val start = endPosition
        val buffer = ByteBuffer.wrap(record)
        var position = start
        while (buffer.hasRemaining()) {
            position += channel.write(buffer, position)
        }
        endPosition = position
        return start
    }

    fun read(position: Long, length: Int): ByteArray {
        val bytes = ByteArray(length)
        val buffer = ByteBuffer.wrap(bytes)
        var at = position
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer, at)
            if (read < 0) {
                throw HoardException("${file.name} ends at $at, expected $length bytes from offset $position")
            }
            at += read
        }
        return bytes
    }

    fun sync() {
        channel.force(false)
    }

    fun truncate(length: Long) {
        channel.truncate(length)
        endPosition = length
    }

    override fun close() {
        handle.close()
    }

    companion object {
        private const val LOG_SUFFIX = ".log"
        private const val HINT_SUFFIX = ".hint"

        fun open(directory: File, id: SegmentId): Segment {
            val file = logFile(directory, id)
            return Segment(id, file, RandomAccessFile(file, "rw"))
        }

        fun logFile(directory: File, id: SegmentId): File = File(directory, name(id) + LOG_SUFFIX)

        fun hintFile(directory: File, id: SegmentId): File = File(directory, name(id) + HINT_SUFFIX)

        /** Segment ids present in [directory], ascending. Files that are not numbered logs are ignored. */
        fun listIds(directory: File): List<SegmentId> {
            val names = directory.list() ?: return emptyList()
            return names
                .filter { it.endsWith(LOG_SUFFIX) }
                .mapNotNull { name ->
                    val digits = name.removeSuffix(LOG_SUFFIX)
                    if (digits.isEmpty() || !digits.all(Char::isDigit)) null else digits.toIntOrNull()
                }
                .map(::SegmentId)
                .sorted()
        }

        private fun name(id: SegmentId): String = String.format(Locale.ROOT, "%06d", id.value)
    }
}
