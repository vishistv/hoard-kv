package dev.vishistv.hoard

import java.io.File
import java.io.IOException
import java.nio.channels.ClosedChannelException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

private val EMPTY_VALUE = ByteArray(0)
private const val CHANGE_BUFFER = 256
private const val MAX_READ_ATTEMPTS = 8

/**
 * An embedded key value store backed by append only log segments and an in-memory key directory.
 *
 * Values are appended to the newest segment and the key directory remembers where each key's newest
 * record landed, so a read costs one map lookup and one positional file read. Nothing is ever updated
 * in place, which is what makes a crash recoverable: the tail of the log is either a complete record or
 * it is discarded.
 *
 * Keys are UTF-8 strings of at least one and at most 65535 bytes. Values may be empty. Every key lives
 * in memory for as long as the store is open.
 *
 * One writer at a time, any number of readers. A directory may only be open in one [Hoard] at a time,
 * in one process. The store creates no threads: rotation, compaction, and flushing all happen on the
 * thread that called in.
 *
 * ```
 * Hoard.open(File(context.filesDir, "prefs")).use { hoard ->
 *     hoard.putString("theme", "dark")
 *     println(hoard.getString("theme"))
 * }
 * ```
 */
public class Hoard private constructor(
    private val directory: File,
    private val options: HoardOptions,
    private val directoryLock: DirectoryLock,
    opened: OpenedStore,
) : AutoCloseable {

    private val writeLock = ReentrantLock()
    private val compactionLock = ReentrantLock()
    private val keyDir = KeyDir()
    private val segments = ConcurrentHashMap(opened.segments)
    private val changeFlow = MutableSharedFlow<Change>(extraBufferCapacity = CHANGE_BUFFER)

    private var active: Segment = opened.active
    private var activeIndex: LinkedHashMap<String, IndexEntry> = opened.activeIndex
    private var nextSegmentId: Int = opened.nextSegmentId
    private var liveBytes: Long = opened.liveBytes
    private var totalBytes: Long = opened.totalBytes
    private var lastTimestamp: Long = opened.lastTimestamp
    private var compactionDue: Boolean = false
    private var batching: Boolean = false

    @Volatile
    private var closed: Boolean = false

    init {
        keyDir.putAll(opened.locations)
    }

    /** Number of keys that can currently be read. */
    public val size: Int
        get() {
            checkOpen()
            return keyDir.size
        }

    /** The value stored under [key], or null when the key is absent. */
    public fun get(key: String): ByteArray? {
        checkOpen()
        requireUsableKey(key)
        var attempts = 0
        while (true) {
            checkOpen()
            val location = keyDir[key] ?: return null
            val segment = segments[location.segment]
            if (segment != null) {
                try {
                    return segment.read(location.valueOffset, location.valueLength)
                } catch (e: ClosedChannelException) {
                    // Compaction retired this segment between the lookup and the read, so look again.
                } catch (e: IOException) {
                    throw HoardException("Could not read $key from ${segment.file.name}", e)
                }
            }
            if (++attempts > MAX_READ_ATTEMPTS) {
                throw HoardException("Gave up reading $key while compaction kept moving it")
            }
        }
    }

    /**
     * Stores [value] under [key], replacing whatever was there.
     *
     * The key must hold between 1 and 65535 UTF-8 bytes. The value array is not retained.
     */
    public fun put(key: String, value: ByteArray) {
        val keyBytes = encodeKey(key)
        writeLock.withLock {
            checkOpen()
            checkNotBatching()
            val timestamp = nextTimestamp()
            val record = RecordCodec.encodeRecord(timestamp, RecordCodec.FLAG_NONE, keyBytes, value)
            val location = append(record, keyBytes.size, value.size, timestamp)
            applyWrite(key, location, tombstone = false)
            publish(key, value)
            finishWrite()
        }
        runDueCompaction()
    }

    /** Removes [key] and reports whether it was there. */
    public fun delete(key: String): Boolean {
        val keyBytes = encodeKey(key)
        val removed = writeLock.withLock {
            checkOpen()
            checkNotBatching()
            if (key !in keyDir) {
                false
            } else {
                val timestamp = nextTimestamp()
                val record = RecordCodec.encodeRecord(timestamp, RecordCodec.FLAG_TOMBSTONE, keyBytes, EMPTY_VALUE)
                val location = append(record, keyBytes.size, 0, timestamp)
                applyWrite(key, location, tombstone = true)
                publish(key, null)
                finishWrite()
                true
            }
        }
        runDueCompaction()
        return removed
    }

    public operator fun contains(key: String): Boolean {
        checkOpen()
        requireUsableKey(key)
        return key in keyDir
    }

    /**
     * Applies every write staged in [block] together.
     *
     * Members are appended before a commit record, and readers only see them once that record is on
     * disk. A crash part way through leaves the members behind as an uncommitted tail that recovery
     * drops. If [block] throws, the tail is removed straight away and the exception propagates.
     */
    public fun batch(block: WriteBatch.() -> Unit) {
        writeLock.withLock {
            checkOpen()
            checkNotBatching()
            val start = active.endPosition
            val recorder = Recorder()
            batching = true
            try {
                recorder.block()
                if (recorder.staged.isNotEmpty()) {
                    commit(recorder.staged)
                }
            } catch (e: Throwable) {
                try {
                    rollbackTo(start)
                } catch (failed: IOException) {
                    e.addSuppressed(failed)
                }
                throw e
            } finally {
                batching = false
                recorder.staging = false
            }
            if (recorder.staged.isNotEmpty()) {
                finishWrite()
            }
        }
        runDueCompaction()
    }

    /** Live keys starting with [prefix], in no particular order. */
    public fun keys(prefix: String = ""): List<String> {
        checkOpen()
        return keyDir.keys(prefix)
    }

    /**
     * Values of [key] as they change, with null for a delete.
     *
     * Only changes made after collection starts are seen. Emission never blocks a writer, so a
     * collector that falls more than 256 changes behind misses the ones in between. The flow does not
     * complete when the store closes, so collect it in a scope you cancel.
     */
    public fun watch(key: String): Flow<ByteArray?> {
        checkOpen()
        requireUsableKey(key)
        return changeFlow.filter { it.key == key }.map { it.value }
    }

    /** Every committed write, in the order it was applied. Carries the same caveats as [watch]. */
    public fun changes(): Flow<Change> {
        checkOpen()
        return changeFlow.asSharedFlow()
    }

    /**
     * Rewrites every sealed segment, keeping only records the key directory still points at.
     *
     * Runs on the calling thread. Readers and the writer keep working while the copy is made, and the
     * new files are swapped in at the end. A key rewritten during the copy keeps its newer record.
     */
    public fun compact() {
        compactionLock.withLock {
            val plan = writeLock.withLock {
                checkOpen()
                checkNotBatching()
                CompactionPlan(
                    retiring = segments.keys.filter { it != active.id }.sorted(),
                    live = keyDir.snapshot(),
                )
            }
            if (plan.retiring.isEmpty()) return
            val output = copyLiveRecords(plan)
            writeLock.withLock {
                if (closed) discard(output) else install(output, plan.retiring)
            }
        }
    }

    /** Forces the active segment to the storage device, whatever the [SyncMode] is. */
    public fun sync() {
        writeLock.withLock {
            checkOpen()
            try {
                active.sync()
            } catch (e: IOException) {
                throw HoardException("Could not flush ${active.file.name}", e)
            }
        }
    }

    public fun stats(): HoardStats = writeLock.withLock {
        checkOpen()
        HoardStats(
            liveKeys = keyDir.size,
            segments = segments.size,
            liveBytes = liveBytes,
            deadBytes = totalBytes - liveBytes,
            activeSegmentBytes = active.endPosition,
        )
    }

    /** Closes every file and releases the directory lock. Calling it twice is harmless. */
    override fun close() {
        writeLock.withLock {
            if (closed) return
            closed = true
            try {
                if (options.syncMode != SyncMode.Never) {
                    active.sync()
                }
            } catch (e: IOException) {
                throw HoardException("Could not flush ${active.file.name} while closing", e)
            } finally {
                segments.values.forEach(Segment::close)
                segments.clear()
                directoryLock.close()
            }
        }
    }

    private fun append(record: ByteArray, keyLength: Int, valueLength: Int, timestamp: Long): Location {
        val offset = try {
            active.append(record)
        } catch (e: IOException) {
            throw HoardException("Could not append to ${active.file.name}", e)
        }
        totalBytes += record.size
        return Location(active.id, offset, keyLength, valueLength, timestamp)
    }

    /** Returns whether the visible state of the store changed, which a tombstone for a missing key does not. */
    private fun applyWrite(key: String, location: Location, tombstone: Boolean): Boolean {
        val previous = if (tombstone) keyDir.remove(key) else keyDir.put(key, location)
        if (previous != null) {
            liveBytes -= previous.recordBytes
        }
        if (!tombstone) {
            liveBytes += location.recordBytes
        }
        activeIndex[key] = IndexEntry(
            key = key,
            keyLength = location.keyLength,
            timestamp = location.timestamp,
            offset = location.offset,
            valueLength = location.valueLength,
            tombstone = tombstone,
        )
        return !tombstone || previous != null
    }

    private fun commit(staged: List<StagedWrite>) {
        val record = RecordCodec.encodeRecord(
            timestamp = nextTimestamp(),
            flags = RecordCodec.FLAG_BATCH_COMMIT,
            key = EMPTY_VALUE,
            value = EMPTY_VALUE,
        )
        try {
            active.append(record)
        } catch (e: IOException) {
            throw HoardException("Could not commit a batch to ${active.file.name}", e)
        }
        totalBytes += record.size
        for (write in staged) {
            if (applyWrite(write.key, write.location, write.tombstone)) {
                publish(write.key, write.value)
            }
        }
    }

    private fun rollbackTo(offset: Long) {
        totalBytes -= active.endPosition - offset
        active.truncate(offset)
    }

    private fun finishWrite() {
        if (options.syncMode == SyncMode.EveryWrite) {
            try {
                active.sync()
            } catch (e: IOException) {
                throw HoardException("Could not flush ${active.file.name}", e)
            }
        }
        if (active.endPosition >= options.maxSegmentBytes) {
            try {
                rotate()
            } catch (e: IOException) {
                throw HoardException("Could not seal ${active.file.name}", e)
            }
        }
    }

    private fun rotate() {
        if (options.syncMode != SyncMode.Never) {
            active.sync()
        }
        HintFile.write(directory, active.id, activeIndex.values)
        activeIndex = LinkedHashMap()
        active = newSegment().also { segments[it.id] = it }
        val ratio = options.autoCompactDeadRatio
        if (ratio != null && totalBytes > 0L && (totalBytes - liveBytes).toDouble() / totalBytes > ratio) {
            compactionDue = true
        }
    }

    // Compaction has to run outside the write lock, so a rotation only marks it as due and the public
    // entry point picks it up once the write that triggered it has finished.
    private fun runDueCompaction() {
        val due = writeLock.withLock {
            val pending = compactionDue && !closed
            compactionDue = false
            pending
        }
        if (due) {
            compact()
        }
    }

    private fun copyLiveRecords(plan: CompactionPlan): CompactionOutput {
        val retiring = plan.retiring.toSet()
        val output = CompactionOutput()
        var target: Segment? = null
        var index = LinkedHashMap<String, IndexEntry>()
        try {
            for ((key, from) in plan.live) {
                if (from.segment !in retiring) continue
                val source = segments[from.segment] ?: continue
                val record = source.read(from.offset, from.recordBytes)
                if (!RecordCodec.verify(record)) {
                    throw HoardException("Record for $key in ${source.file.name} failed its checksum")
                }
                // The copy is no longer part of the batch it was written in, and an orphaned member
                // would be dropped the next time the store is opened.
                RecordCodec.rewriteFlags(record, RecordCodec.FLAG_NONE)

                var into = target
                if (into == null || into.endPosition + record.size > options.maxSegmentBytes) {
                    if (into != null) seal(into, index)
                    into = newSegment()
                    index = LinkedHashMap()
                    output.segments += into
                    target = into
                }
                val offset = into.append(record)
                index[key] = IndexEntry(
                    key = key,
                    keyLength = from.keyLength,
                    timestamp = from.timestamp,
                    offset = offset,
                    valueLength = from.valueLength,
                    tombstone = false,
                )
                output.moves += Move(
                    key = key,
                    from = from,
                    to = Location(into.id, offset, from.keyLength, from.valueLength, from.timestamp),
                )
            }
            target?.let { seal(it, index) }
        } catch (e: IOException) {
            discard(output)
            throw HoardException("Could not compact $directory", e)
        } catch (e: Throwable) {
            discard(output)
            throw e
        }
        return output
    }

    // Compaction deletes the only other copy of these records, so they are forced even when the store
    // was opened with SyncMode.Never.
    private fun seal(segment: Segment, index: LinkedHashMap<String, IndexEntry>) {
        segment.sync()
        HintFile.write(directory, segment.id, index.values)
    }

    private fun install(output: CompactionOutput, retiring: List<SegmentId>) {
        for (segment in output.segments) {
            segments[segment.id] = segment
            totalBytes += segment.endPosition
        }
        keyDir.applyUnchanged(output.moves)
        for (id in retiring) {
            val segment = segments.remove(id) ?: continue
            totalBytes -= segment.endPosition
            segment.close()
            segment.file.delete()
            HintFile.delete(directory, id)
        }
    }

    private fun discard(output: CompactionOutput) {
        for (segment in output.segments) {
            segment.close()
            segment.file.delete()
            HintFile.delete(directory, segment.id)
        }
    }

    private fun newSegment(): Segment = Segment.open(directory, writeLock.withLock { SegmentId(nextSegmentId++) })

    private fun nextTimestamp(): Long {
        // Recovery orders records by timestamp, so two records for one key must never share one. Driving
        // the clock forward by hand also keeps that true when the system clock steps backwards.
        val now = System.currentTimeMillis()
        lastTimestamp = if (now > lastTimestamp) now else lastTimestamp + 1
        return lastTimestamp
    }

    private fun publish(key: String, value: ByteArray?) {
        if (changeFlow.subscriptionCount.value == 0) return
        changeFlow.tryEmit(Change(key, value?.copyOf()))
    }

    private fun checkOpen() {
        if (closed) throw HoardException("This store is closed")
    }

    // Only the thread inside batch() can see this set, because every other thread is waiting on the write
    // lock. A write that slipped past the batch would split its members across segments and lose them.
    private fun checkNotBatching() {
        if (batching) throw HoardException("A batch is open, stage this write on the WriteBatch instead")
    }

    private fun requireUsableKey(key: String) {
        if (key.isEmpty()) throw HoardException("Keys cannot be empty")
    }

    private fun encodeKey(key: String): ByteArray {
        requireUsableKey(key)
        val bytes = key.toByteArray(Charsets.UTF_8)
        if (bytes.size > RecordCodec.MAX_KEY_BYTES) {
            throw HoardException("Key is ${bytes.size} bytes, the limit is ${RecordCodec.MAX_KEY_BYTES}")
        }
        return bytes
    }

    private class StagedWrite(
        val key: String,
        val location: Location,
        val tombstone: Boolean,
        val value: ByteArray?,
    )

    private class CompactionPlan(val retiring: List<SegmentId>, val live: Map<String, Location>)

    private class CompactionOutput(
        val segments: MutableList<Segment> = ArrayList(),
        val moves: MutableList<Move> = ArrayList(),
    )

    private inner class Recorder : WriteBatch {

        val staged = ArrayList<StagedWrite>()
        var staging = true

        override fun put(key: String, value: ByteArray) {
            val keyBytes = stage(key)
            val timestamp = nextTimestamp()
            val record = RecordCodec.encodeRecord(timestamp, RecordCodec.FLAG_BATCH_MEMBER, keyBytes, value)
            val location = append(record, keyBytes.size, value.size, timestamp)
            staged += StagedWrite(key, location, tombstone = false, value = value)
        }

        override fun delete(key: String) {
            val keyBytes = stage(key)
            val timestamp = nextTimestamp()
            val flags = RecordCodec.FLAG_BATCH_MEMBER or RecordCodec.FLAG_TOMBSTONE
            val record = RecordCodec.encodeRecord(timestamp, flags, keyBytes, EMPTY_VALUE)
            val location = append(record, keyBytes.size, 0, timestamp)
            staged += StagedWrite(key, location, tombstone = true, value = null)
        }

        private fun stage(key: String): ByteArray {
            if (!staging) throw HoardException("This batch has already been applied")
            return encodeKey(key)
        }
    }

    public companion object {

        /**
         * Opens the store in [directory], creating it when it is not there.
         *
         * Recovery reads every segment back, repairs a torn tail, and rebuilds the key directory before
         * returning. The directory stays locked until [close].
         *
         * @throws HoardException if the directory cannot be created, is already open, or cannot be read.
         */
        public fun open(directory: File, options: HoardOptions = HoardOptions()): Hoard {
            if (!directory.isDirectory && !directory.mkdirs()) {
                throw HoardException("Could not create the store directory $directory")
            }
            val lock = DirectoryLock.acquire(directory)
            try {
                return Hoard(directory, options, lock, recoverStore(directory, options))
            } catch (e: IOException) {
                lock.close()
                throw HoardException("Could not open the store in $directory", e)
            } catch (e: Throwable) {
                lock.close()
                throw e
            }
        }
    }
}
