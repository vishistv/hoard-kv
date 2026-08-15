package dev.vishistv.hoard

import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SegmentTest {

    @TempDir
    lateinit var directory: File

    @Test
    fun `append returns the offset it wrote at and moves the end forward`() {
        Segment.open(directory, SegmentId(1)).use { segment ->
            assertEquals(0L, segment.append(ByteArray(10)))
            assertEquals(10L, segment.append(ByteArray(4)))
            assertEquals(14L, segment.endPosition)
        }
    }

    @Test
    fun `reads come back byte for byte from any offset`() {
        Segment.open(directory, SegmentId(1)).use { segment ->
            val first = "first".toByteArray()
            val second = "second".toByteArray()
            val firstOffset = segment.append(first)
            val secondOffset = segment.append(second)

            assertContentEquals(second, segment.read(secondOffset, second.size))
            assertContentEquals(first, segment.read(firstOffset, first.size))
        }
    }

    @Test
    fun `reading past the end of the file fails loudly`() {
        Segment.open(directory, SegmentId(1)).use { segment ->
            segment.append(ByteArray(8))

            assertFailsWith<HoardException> { segment.read(4, 16) }
        }
    }

    @Test
    fun `truncate shortens the file and rewinds the end position`() {
        Segment.open(directory, SegmentId(1)).use { segment ->
            segment.append(ByteArray(64))

            segment.truncate(20L)

            assertEquals(20L, segment.endPosition)
            assertEquals(20L, Segment.logFile(directory, SegmentId(1)).length())
        }
    }

    @Test
    fun `reopening picks up the existing length`() {
        Segment.open(directory, SegmentId(3)).use { it.append(ByteArray(32)) }

        Segment.open(directory, SegmentId(3)).use { segment ->
            assertEquals(32L, segment.endPosition)
            assertEquals(32L, segment.append(ByteArray(1)))
        }
    }

    @Test
    fun `segment files are numbered with six digits`() {
        assertEquals("000001.log", Segment.logFile(directory, SegmentId(1)).name)
        assertEquals("000042.hint", Segment.hintFile(directory, SegmentId(42)).name)
    }

    @Test
    fun `listing ids skips files that are not numbered logs`() {
        Segment.open(directory, SegmentId(2)).use { }
        Segment.open(directory, SegmentId(10)).use { }
        File(directory, "hoard.lock").createNewFile()
        File(directory, "000002.hint").createNewFile()
        File(directory, "000002.hint.tmp").createNewFile()
        File(directory, "notes.log").createNewFile()
        File(directory, "-1.log").createNewFile()
        File(directory, "+3.log").createNewFile()
        File(directory, ".log").createNewFile()

        assertEquals(listOf(SegmentId(2), SegmentId(10)), Segment.listIds(directory))
    }

    @Test
    fun `listing an empty directory finds nothing`() {
        assertEquals(emptyList(), Segment.listIds(directory))
    }
}
