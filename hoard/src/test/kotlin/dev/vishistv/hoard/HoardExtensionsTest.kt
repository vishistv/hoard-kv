package dev.vishistv.hoard

import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HoardExtensionsTest {

    @TempDir
    lateinit var directory: File

    @Test
    fun `strings round trip as utf-8`() {
        Hoard.open(directory).use { hoard ->
            hoard.putString("greeting", "hello")
            hoard.putString("kana", "こんにちは")

            assertEquals("hello", hoard.getString("greeting"))
            assertEquals("こんにちは", hoard.getString("kana"))
            assertContentEquals("hello".toByteArray(Charsets.UTF_8), hoard.get("greeting"))
        }
    }

    @Test
    fun `an empty string is not the same as a missing key`() {
        Hoard.open(directory).use { hoard ->
            hoard.putString("blank", "")

            assertEquals("", hoard.getString("blank"))
            assertNull(hoard.getString("absent"))
        }
    }

    @Test
    fun `longs round trip in big endian`() {
        Hoard.open(directory).use { hoard ->
            hoard.putLong("one", 1L)
            hoard.putLong("min", Long.MIN_VALUE)
            hoard.putLong("max", Long.MAX_VALUE)
            hoard.putLong("negative", -42L)

            assertEquals(1L, hoard.getLong("one"))
            assertEquals(Long.MIN_VALUE, hoard.getLong("min"))
            assertEquals(Long.MAX_VALUE, hoard.getLong("max"))
            assertEquals(-42L, hoard.getLong("negative"))
            assertContentEquals(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 1), hoard.get("one"))
        }
    }

    @Test
    fun `reading a value that is not eight bytes as a long fails loudly`() {
        Hoard.open(directory).use { hoard ->
            hoard.putString("text", "not a long")

            assertFailsWith<HoardException> { hoard.getLong("text") }
            assertNull(hoard.getLong("absent"))
        }
    }

    @Test
    fun `typed values survive a reopen`() {
        Hoard.open(directory).use { hoard ->
            hoard.putString("greeting", "hello")
            hoard.putLong("counter", 99L)
        }

        Hoard.open(directory).use { hoard ->
            assertEquals("hello", hoard.getString("greeting"))
            assertEquals(99L, hoard.getLong("counter"))
        }
    }
}
