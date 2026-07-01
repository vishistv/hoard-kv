package dev.vishistv.hoard

import java.io.File

/** The state [Hoard.open] starts from once the directory has been read back. */
internal class OpenedStore(
    val segments: Map<SegmentId, Segment>,
    val active: Segment,
    val nextSegmentId: Int,
    val locations: Map<String, Location>,
    val activeIndex: LinkedHashMap<String, IndexEntry>,
    val liveBytes: Long,
    val totalBytes: Long,
    val lastTimestamp: Long,
)

private class Candidate(val segment: SegmentId, val entry: IndexEntry)

/**
 * Rebuilds the key directory from the files in [directory].
 *
 * Sealed segments come from their hint file when there is one, and are scanned otherwise. The highest
 * numbered segment is always scanned, because it is the one writes append to. A segment that ends in a
 * partial record, a failed checksum, or a batch that never committed is cut back to its last good offset.
 */
internal fun recoverStore(directory: File, options: HoardOptions): OpenedStore {
    val present = Segment.listIds(directory)
    if (present.isEmpty()) {
        val first = Segment.open(directory, SegmentId(1))
        return OpenedStore(
            segments = mapOf(first.id to first),
            active = first,
            nextSegmentId = 2,
            locations = emptyMap(),
            activeIndex = LinkedHashMap(),
            liveBytes = 0L,
            totalBytes = 0L,
            lastTimestamp = 0L,
        )
    }

    val activeId = present.last()
    // A crash just after a rotation, or a compaction that ran right after one, leaves an empty segment
    // behind. It holds no records, so it is dropped instead of being scanned and hinted on every open.
    val ids = present.filter { it == activeId || Segment.logFile(directory, it).length() > 0L }
    for (id in present) {
        if (id !in ids) {
            Segment.logFile(directory, id).delete()
            HintFile.delete(directory, id)
        }
    }
    // Writes append to the active segment, so a hint left over from when it was sealed no longer fits it.
    HintFile.delete(directory, activeId)

    val segments = LinkedHashMap<SegmentId, Segment>()
    try {
        for (id in ids) {
            segments[id] = Segment.open(directory, id)
        }
        return rebuild(directory, options, segments, activeId)
    } catch (e: Throwable) {
        segments.values.forEach(Segment::close)
        throw e
    }
}

private fun rebuild(
    directory: File,
    options: HoardOptions,
    segments: Map<SegmentId, Segment>,
    activeId: SegmentId,
): OpenedStore {
    val winners = HashMap<String, Candidate>()
    var activeIndex = LinkedHashMap<String, IndexEntry>()
    var lastTimestamp = 0L

    for ((id, segment) in segments) {
        val entries: Collection<IndexEntry> = if (id == activeId) {
            val scan = repair(segment, options)
            activeIndex = scan.entries
            scan.entries.values
        } else {
            HintFile.read(directory, id, segment.endPosition) ?: rebuildHint(directory, segment, options)
        }
        for (entry in entries) {
            // Each key appears at most once per segment and segments are visited in ascending order, so
            // accepting anything that is not older is the documented tie break: newer timestamp first,
            // then the higher segment.
            val winner = winners[entry.key]
            if (winner == null || entry.timestamp >= winner.entry.timestamp) {
                winners[entry.key] = Candidate(id, entry)
            }
            if (entry.timestamp > lastTimestamp) {
                lastTimestamp = entry.timestamp
            }
        }
    }

    val locations = HashMap<String, Location>(winners.size)
    var liveBytes = 0L
    for ((key, winner) in winners) {
        if (winner.entry.tombstone) continue
        val location = Location(
            segment = winner.segment,
            offset = winner.entry.offset,
            keyLength = winner.entry.keyLength,
            valueLength = winner.entry.valueLength,
            timestamp = winner.entry.timestamp,
        )
        locations[key] = location
        liveBytes += location.recordBytes
    }

    return OpenedStore(
        segments = segments,
        active = segments.getValue(activeId),
        nextSegmentId = activeId.value + 1,
        locations = locations,
        activeIndex = activeIndex,
        liveBytes = liveBytes,
        totalBytes = segments.values.sumOf { it.endPosition },
        lastTimestamp = lastTimestamp,
    )
}

private fun rebuildHint(directory: File, segment: Segment, options: HoardOptions): Collection<IndexEntry> {
    val scan = repair(segment, options)
    HintFile.write(directory, segment.id, scan.entries.values)
    options.onRecovery?.invoke(RecoveryEvent.HintRebuilt(segment.id.value))
    return scan.entries.values
}

private fun repair(segment: Segment, options: HoardOptions): SegmentScan {
    val scan = scanSegment(segment.file)
    val report = options.onRecovery
    if (scan.discardedBatchRecords > 0) {
        report?.invoke(RecoveryEvent.DiscardedBatch(segment.id.value, scan.discardedBatchRecords))
    }
    if (scan.corrupt) {
        report?.invoke(RecoveryEvent.TruncatedTail(segment.id.value, segment.endPosition - scan.validBytes))
    }
    if (scan.validBytes < segment.endPosition) {
        segment.truncate(scan.validBytes)
    }
    return scan
}
