package dev.vishistv.hoard.bench

import dev.vishistv.hoard.Hoard
import dev.vishistv.hoard.HoardOptions
import java.io.File
import java.util.Locale
import kotlin.random.Random
import kotlin.system.measureNanoTime

private const val RECORDS = 200_000
private const val OVERWRITES = 100_000
private const val VALUE_BYTES = 100
private const val SEGMENT_BYTES = 8L * 1024 * 1024

fun main(args: Array<String>) {
    val directory = File(args.firstOrNull() ?: "build/hoard-bench")
    directory.deleteRecursively()

    describe(directory)

    val keys = Array(RECORDS) { String.format(Locale.ROOT, "key%013d", it) }
    val value = ByteArray(VALUE_BYTES) { it.toByte() }
    val random = Random(7)

    Hoard.open(directory, HoardOptions(maxSegmentBytes = SEGMENT_BYTES, autoCompactDeadRatio = null)).use { hoard ->
        report("put", RECORDS) {
            for (key in keys) hoard.put(key, value)
        }
        report("get", RECORDS) {
            repeat(RECORDS) { hoard.get(keys[random.nextInt(RECORDS)]) }
        }
        report("overwrite", OVERWRITES) {
            repeat(OVERWRITES) { hoard.put(keys[random.nextInt(RECORDS)], value) }
        }

        val before = hoard.stats()
        val beforeBytes = directorySize(directory)
        val nanos = measureNanoTime { hoard.compact() }
        val after = hoard.stats()

        println()
        println(String.format(Locale.ROOT, "compact    %.2f s", nanos / 1e9))
        println(line("directory", beforeBytes, directorySize(directory)))
        println(line("live", before.liveBytes, after.liveBytes))
        println(line("dead", before.deadBytes, after.deadBytes))
        println(String.format(Locale.ROOT, "%-10s %10d -> %10d", "segments", before.segments, after.segments))
        println(String.format(Locale.ROOT, "%-10s %10d", "keys", after.liveKeys))
    }
}

private fun describe(directory: File) {
    println("hoard benchmark: $RECORDS puts, $RECORDS random gets, $OVERWRITES overwrites, then a compaction")
    val segmentMegabytes = SEGMENT_BYTES / (1024 * 1024)
    println("keys are 16 bytes, values are $VALUE_BYTES bytes, segments are sealed at $segmentMegabytes MB")
    println()
    println("jvm       ${System.getProperty("java.vm.name")} ${System.getProperty("java.version")}")
    println("os        ${System.getProperty("os.name")} ${System.getProperty("os.version")}")
    println("arch      ${System.getProperty("os.arch")}")
    println("cpus      ${Runtime.getRuntime().availableProcessors()}")
    println("store     ${directory.absolutePath}")
    println()
}

private inline fun report(phase: String, operations: Int, block: () -> Unit) {
    val nanos = measureNanoTime(block)
    val perSecond = operations * 1_000_000_000.0 / nanos
    val format = "%-10s %,9d ops  %6.2f s  %,12.0f ops/sec"
    println(String.format(Locale.ROOT, format, phase, operations, nanos / 1e9, perSecond))
}

private fun line(label: String, before: Long, after: Long): String =
    String.format(Locale.ROOT, "%-10s %,10d -> %,10d bytes", label, before, after)

private fun directorySize(directory: File): Long = directory.listFiles()?.sumOf { it.length() } ?: 0L
