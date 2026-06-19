package dev.vishistv.hoard

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class KeyDirTest {

    private val keyDir = KeyDir()

    @Test
    fun `put replaces the previous location and returns it`() {
        val first = location(offset = 0)
        val second = location(offset = 64)

        assertNull(keyDir.put("a", first))
        assertEquals(first, keyDir.put("a", second))
        assertEquals(second, keyDir["a"])
    }

    @Test
    fun `remove drops the key`() {
        keyDir.put("a", location(offset = 0))

        assertEquals(location(offset = 0), keyDir.remove("a"))

        assertNull(keyDir["a"])
        assertFalse("a" in keyDir)
        assertEquals(0, keyDir.size)
    }

    @Test
    fun `keys can be filtered by prefix`() {
        keyDir.put("user:1", location(offset = 0))
        keyDir.put("user:2", location(offset = 1))
        keyDir.put("session:1", location(offset = 2))

        assertEquals(listOf("user:1", "user:2"), keyDir.keys("user:").sorted())
        assertEquals(3, keyDir.keys("").size)
        assertTrue(keyDir.keys("missing").isEmpty())
    }

    @Test
    fun `a snapshot does not see later writes`() {
        keyDir.put("a", location(offset = 0))

        val snapshot = keyDir.snapshot()
        keyDir.put("b", location(offset = 8))

        assertEquals(setOf("a"), snapshot.keys)
        assertEquals(2, keyDir.size)
    }

    @Test
    fun `moves only apply to keys that did not change`() {
        val stale = location(offset = 0)
        val current = location(offset = 128)
        keyDir.put("kept", stale)
        keyDir.put("rewritten", current)

        val applied = keyDir.applyUnchanged(
            listOf(
                Move("kept", from = stale, to = location(segment = 9, offset = 0)),
                Move("rewritten", from = stale, to = location(segment = 9, offset = 40)),
            ),
        )

        assertEquals(1, applied)
        assertEquals(location(segment = 9, offset = 0), keyDir["kept"])
        assertEquals(current, keyDir["rewritten"])
    }

    private fun location(segment: Int = 1, offset: Long) =
        Location(SegmentId(segment), offset, keyLength = 4, valueLength = 8, timestamp = 1L)
}
