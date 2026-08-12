package dev.vishistv.hoard

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * The `NNNNNN.hint` sidecar that lets a sealed segment be loaded without reading its records.
 *
 * A hint is forced and then renamed into place, because a half written hint that still parses would
 * silently drop keys, which no amount of checksumming on the log itself would catch.
 */
internal object HintFile {

    private const val TEMP_SUFFIX = ".tmp"
    private const val BUFFER_BYTES = 64 * 1024

    fun write(directory: File, id: SegmentId, entries: Collection<IndexEntry>) {
        val target = Segment.hintFile(directory, id)
        val temp = File(directory, target.name + TEMP_SUFFIX)
        FileOutputStream(temp).use { file ->
            val sink = DataOutputStream(BufferedOutputStream(file, BUFFER_BYTES))
            for (entry in entries) {
                RecordCodec.writeHintEntry(sink, entry, entry.key.toByteArray(Charsets.UTF_8))
            }
            sink.flush()
            file.fd.sync()
        }
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) {
                throw HoardException("Could not put ${temp.name} in place of ${target.name}")
            }
        }
    }

    /** Entries recorded for [id], or null when there is no hint or it does not describe the segment. */
    fun read(directory: File, id: SegmentId, segmentBytes: Long): List<IndexEntry>? {
        val file = Segment.hintFile(directory, id)
        if (!file.isFile) return null
        val fileBytes = file.length()
        if (fileBytes == 0L) return null

        val entries = ArrayList<IndexEntry>()
        try {
            FileInputStream(file).use { stream ->
                val source = DataInputStream(BufferedInputStream(stream, BUFFER_BYTES))
                var consumed = 0L
                while (consumed < fileBytes) {
                    if (fileBytes - consumed < RecordCodec.HINT_HEADER_BYTES) return null
                    val entry = RecordCodec.readHintEntry(source)
                    consumed += RecordCodec.hintEntrySize(entry.keyLength)
                    if (consumed > fileBytes || !describes(entry, segmentBytes)) return null
                    entries += entry
                }
            }
        } catch (e: IOException) {
            // A hint that will not parse is not fatal: the segment is scanned and a fresh hint written.
            return null
        }
        return entries
    }

    fun delete(directory: File, id: SegmentId) {
        val target = Segment.hintFile(directory, id)
        target.delete()
        File(directory, target.name + TEMP_SUFFIX).delete()
    }

    private fun describes(entry: IndexEntry, segmentBytes: Long): Boolean {
        if (entry.keyLength == 0 || entry.valueLength < 0 || entry.offset < 0) return false
        return entry.offset + RecordCodec.recordSize(entry.keyLength, entry.valueLength) <= segmentBytes
    }
}
