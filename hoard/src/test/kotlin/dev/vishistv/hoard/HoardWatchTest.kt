package dev.vishistv.hoard

import app.cash.turbine.test
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HoardWatchTest {

    @TempDir
    lateinit var directory: File

    @Test
    fun `watch reports each new value and a null for a delete`() = runTest {
        Hoard.open(directory).use { hoard ->
            hoard.watch("planet").test {
                hoard.put("planet", "saturn".toByteArray())
                assertContentEquals("saturn".toByteArray(), awaitItem())

                hoard.put("planet", "jupiter".toByteArray())
                assertContentEquals("jupiter".toByteArray(), awaitItem())

                hoard.delete("planet")
                assertNull(awaitItem())
            }
        }
    }

    @Test
    fun `watch ignores other keys`() = runTest {
        Hoard.open(directory).use { hoard ->
            hoard.watch("planet").test {
                hoard.put("moon", "titan".toByteArray())
                hoard.delete("moon")
                hoard.put("planet", "saturn".toByteArray())

                assertContentEquals("saturn".toByteArray(), awaitItem())
                expectNoEvents()
            }
        }
    }

    @Test
    fun `a delete of a key that was never there is not reported`() = runTest {
        Hoard.open(directory).use { hoard ->
            hoard.watch("planet").test {
                hoard.delete("planet")

                expectNoEvents()
            }
        }
    }

    @Test
    fun `a batch delete of a key that was never there is not reported`() = runTest {
        Hoard.open(directory).use { hoard ->
            hoard.changes().test {
                hoard.batch {
                    delete("absent")
                    put("present", "here".toByteArray())
                }

                assertEquals(Change("present", "here".toByteArray()), awaitItem())
                expectNoEvents()
            }
        }
    }

    @Test
    fun `changes reports every committed write in order`() = runTest {
        Hoard.open(directory).use { hoard ->
            hoard.changes().test {
                hoard.put("a", "one".toByteArray())
                hoard.put("b", "two".toByteArray())
                hoard.delete("a")

                assertEquals(Change("a", "one".toByteArray()), awaitItem())
                assertEquals(Change("b", "two".toByteArray()), awaitItem())
                assertEquals(Change("a", null), awaitItem())
            }
        }
    }

    @Test
    fun `a collector only sees changes made after it subscribed`() = runTest {
        Hoard.open(directory).use { hoard ->
            hoard.put("planet", "saturn".toByteArray())

            hoard.watch("planet").test {
                expectNoEvents()

                hoard.put("planet", "jupiter".toByteArray())
                assertContentEquals("jupiter".toByteArray(), awaitItem())
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `batch members reach collectors only once the batch commits`() = runTest(UnconfinedTestDispatcher()) {
        Hoard.open(directory).use { hoard ->
            val seen = mutableListOf<Change>()
            val collector = launch { hoard.changes().collect { seen += it } }

            var duringBatch = listOf(Change("nothing was collected yet", null))
            hoard.batch {
                put("a", "one".toByteArray())
                put("b", "two".toByteArray())
                duringBatch = seen.toList()
            }

            assertEquals(emptyList(), duringBatch)
            assertEquals(listOf(Change("a", "one".toByteArray()), Change("b", "two".toByteArray())), seen)
            collector.cancel()
        }
    }

    @Test
    fun `watch rejects an empty key`() {
        Hoard.open(directory).use { hoard ->
            assertFailsWith<HoardException> { hoard.watch("") }
        }
    }

    @Test
    fun `a closed store hands out no flows`() {
        val hoard = Hoard.open(directory)
        hoard.close()

        assertFailsWith<HoardException> { hoard.watch("planet") }
        assertFailsWith<HoardException> { hoard.changes() }
    }
}
