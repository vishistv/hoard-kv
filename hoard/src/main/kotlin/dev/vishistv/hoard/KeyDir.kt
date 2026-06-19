package dev.vishistv.hoard

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/** A key directory swap prepared by compaction. */
internal data class Move(val key: String, val from: Location, val to: Location)

/**
 * Every live key mapped to the record holding its value.
 *
 * The lock guards the map and nothing else. Readers look a key up, let go, and only then touch the file,
 * so a slow disk never blocks a writer.
 */
internal class KeyDir {

    private val lock = ReentrantReadWriteLock()
    private val entries = HashMap<String, Location>()

    val size: Int get() = lock.read { entries.size }

    operator fun get(key: String): Location? = lock.read { entries[key] }

    operator fun contains(key: String): Boolean = lock.read { entries.containsKey(key) }

    fun put(key: String, location: Location): Location? = lock.write { entries.put(key, location) }

    fun remove(key: String): Location? = lock.write { entries.remove(key) }

    fun putAll(locations: Map<String, Location>): Unit = lock.write { entries.putAll(locations) }

    fun keys(prefix: String): List<String> = lock.read {
        if (prefix.isEmpty()) entries.keys.toList() else entries.keys.filter { it.startsWith(prefix) }
    }

    fun snapshot(): Map<String, Location> = lock.read { HashMap(entries) }

    /**
     * Applies the moves whose key still points at the location compaction copied, and reports how many
     * were applied. A key written while compaction was running keeps its newer record.
     */
    fun applyUnchanged(moves: Collection<Move>): Int = lock.write {
        var applied = 0
        for (move in moves) {
            if (entries[move.key] == move.from) {
                entries[move.key] = move.to
                applied++
            }
        }
        applied
    }
}
