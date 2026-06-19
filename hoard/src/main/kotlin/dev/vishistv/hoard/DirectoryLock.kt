package dev.vishistv.hoard

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException

/**
 * An exclusive claim on a store directory, held for as long as the [Hoard] is open.
 *
 * Hoard is a single writer store, so a second open of the same directory has to fail rather than
 * quietly corrupt the log.
 */
internal class DirectoryLock private constructor(
    private val handle: RandomAccessFile,
    private val lock: FileLock,
) : Closeable {

    override fun close() {
        try {
            lock.release()
        } finally {
            handle.close()
        }
    }

    companion object {
        const val FILE_NAME: String = "hoard.lock"

        fun acquire(directory: File): DirectoryLock {
            val file = File(directory, FILE_NAME)
            val handle = RandomAccessFile(file, "rw")
            val lock = try {
                handle.channel.tryLock()
            } catch (e: OverlappingFileLockException) {
                handle.close()
                throw HoardException("$directory is already open in this process", e)
            } catch (e: IOException) {
                handle.close()
                throw HoardException("Could not lock $directory", e)
            }
            if (lock == null) {
                handle.close()
                throw HoardException("$directory is already open in another process")
            }
            return DirectoryLock(handle, lock)
        }
    }
}
