package dev.vishistv.hoard

import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class HoardOptionsTest {

    @TempDir
    lateinit var directory: File

    @Test
    fun `a segment limit has to be positive`() {
        assertFailsWith<HoardException> { HoardOptions(maxSegmentBytes = 0) }
        assertFailsWith<HoardException> { HoardOptions(maxSegmentBytes = -1) }
    }

    @Test
    fun `a dead ratio has to be a ratio`() {
        assertFailsWith<HoardException> { HoardOptions(autoCompactDeadRatio = -0.1) }
        assertFailsWith<HoardException> { HoardOptions(autoCompactDeadRatio = 1.1) }

        assertEquals(0.0, HoardOptions(autoCompactDeadRatio = 0.0).autoCompactDeadRatio)
        assertEquals(1.0, HoardOptions(autoCompactDeadRatio = 1.0).autoCompactDeadRatio)
        assertEquals(null, HoardOptions(autoCompactDeadRatio = null).autoCompactDeadRatio)
    }

    @ParameterizedTest
    @EnumSource(SyncMode::class)
    fun `every sync mode stores data that survives a reopen`(mode: SyncMode) {
        val options = HoardOptions(maxSegmentBytes = 256, syncMode = mode, autoCompactDeadRatio = null)

        Hoard.open(directory, options).use { hoard ->
            repeat(20) { hoard.put("key-$it", "value-$it".toByteArray()) }
            hoard.sync()
            hoard.delete("key-3")
        }

        Hoard.open(directory, options).use { hoard ->
            assertEquals(19, hoard.size)
            assertContentEquals("value-11".toByteArray(), hoard.get("key-11"))
        }
    }

    @Test
    fun `sync on a closed store fails`() {
        val hoard = Hoard.open(directory)
        hoard.close()

        assertFailsWith<HoardException> { hoard.sync() }
        assertFailsWith<HoardException> { hoard.compact() }
        assertFailsWith<HoardException> { hoard.keys() }
        assertFailsWith<HoardException> { hoard.size }
        assertFailsWith<HoardException> { hoard.batch { } }
    }
}
