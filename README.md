# Hoard

[![CI](https://github.com/vishistv/hoard-kv/actions/workflows/ci.yml/badge.svg)](https://github.com/vishistv/hoard-kv/actions/workflows/ci.yml)

An embedded, crash safe key value store for the JVM and Android, built on append only log segments and an
in-memory key directory.

## Why it exists

Storing a few thousand keys so that they survive a restart is a problem with surprisingly few good answers.
`SharedPreferences` rewrites the whole file on every commit, SQLite is a lot of machinery for something that
is really just a map, and a plain file has no story at all for a process that dies half way through a write.
Hoard is the smallest thing that is genuinely crash safe: every write is one append of a checksummed record,
the tail of the log is either a complete record or it is thrown away on the next open, and reading a key
costs one hash lookup and one positional read. It is about a thousand lines of Kotlin with no dependencies
beyond coroutines, small enough to read in an afternoon and decide for yourself whether you trust it.

## Features

- Append only log segments with CRC32 on every record.
- An in-memory key directory, so a read is one map lookup and one positional file read.
- Crash recovery that cuts back a torn tail, verifies checksums, and reports what it repaired.
- Atomic batches: members become visible together, and a batch cut short by a crash leaves nothing behind.
- Compaction that reclaims dead bytes while readers and the writer keep working.
- Hint files, so reopening a sealed segment does not mean reading it.
- `Flow` based watchers for one key or for every change.
- No background threads and no dependencies beyond `kotlinx-coroutines-core`.
- Pure Kotlin on the JVM, compiled to Java 8 bytecode, runs on Android API 24 and up.

## Installation

Hoard is published through JitPack. Add the repository:

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

Then the dependency:

```kotlin
// build.gradle.kts
dependencies {
    implementation("com.github.vishistv.hoard-kv:hoard:0.1.0")
}
```

The module also publishes itself as `dev.vishistv:hoard:0.1.0` if you run your own repository.

## Quick start

```kotlin
Hoard.open(File(context.filesDir, "hoard")).use { hoard ->
    hoard.putString("theme", "dark")
    hoard.putLong("launches", 12L)

    println(hoard.getString("theme"))  // dark
    println(hoard.size)                // 2

    hoard.batch {
        put("user:1", """{"name":"ada"}""".toByteArray())
        delete("theme")
    }

    println(hoard.keys("user:"))       // [user:1]
    hoard.compact()
}
```

## API overview

`Hoard` is an `AutoCloseable`. One store owns one directory, and the directory stays locked until it closes.

```kotlin
val hoard = Hoard.open(directory, HoardOptions())
```

Reads and writes work in raw bytes. Keys are UTF-8 strings of 1 to 65535 bytes, values may be empty.

```kotlin
hoard.put("planet", "saturn".toByteArray())
hoard.get("planet")          // ByteArray, or null
hoard.delete("planet")       // true if the key was there
"planet" in hoard            // Boolean
hoard.size                   // live key count
hoard.keys("user:")          // live keys with a prefix, in no particular order
```

`HoardExtensions.kt` adds the two conversions almost everyone writes by hand:

```kotlin
hoard.putString("theme", "dark")
hoard.getString("theme")     // String, or null
hoard.putLong("launches", 12L)
hoard.getLong("launches")    // Long, or null, and it throws if the value is not eight bytes
```

A batch appends its members and then one commit record. Nothing in it is readable until `batch` returns, and
if the block throws, the members are removed from the log before the exception propagates.

```kotlin
hoard.batch {
    put("a", "one".toByteArray())
    put("b", "two".toByteArray())
    delete("c")
}
```

Watchers are cold flows over a shared flow of committed writes. They report changes made after collection
starts, not the current value.

```kotlin
hoard.watch("theme").collect { value -> println(value?.toString(Charsets.UTF_8)) }
hoard.changes().collect { (key, value) -> println("$key = $value") }
```

Maintenance runs on the calling thread. Nothing here spawns a thread of its own.

```kotlin
hoard.sync()      // force the active segment to the storage device
hoard.compact()   // rewrite the sealed segments, keeping only live records
hoard.stats()     // HoardStats(liveKeys, segments, liveBytes, deadBytes, activeSegmentBytes)
hoard.close()
```

Every failure Hoard raises is a `HoardException`, including rejected keys, a directory that is already open,
and IO errors, which carry the original `IOException` as their cause.

## Configuration

```kotlin
Hoard.open(
    directory,
    HoardOptions(
        maxSegmentBytes = 64L * 1024 * 1024,
        syncMode = SyncMode.OnRotate,
        autoCompactDeadRatio = 0.5,
        onRecovery = { event -> log(event) },
    ),
)
```

| Option | Default | What it does |
| --- | --- | --- |
| `maxSegmentBytes` | 64 MB | Size at which the active segment is sealed and a new one is started. A record larger than this still fits, in a segment of its own. |
| `syncMode` | `OnRotate` | `Never` leaves flushing to the operating system, `OnRotate` forces when a segment is sealed and when the store closes, `EveryWrite` forces after every committed write. |
| `autoCompactDeadRatio` | `0.5` | Dead to total byte ratio above which sealing a segment also runs `compact()` on the calling thread. Set it to null to compact only when you ask. |
| `onRecovery` | `null` | Called once per `RecoveryEvent` while `open` rebuilds the key directory. |

`RecoveryEvent` is a sealed interface with three cases: `TruncatedTail(segment, droppedBytes)` when a segment
ended in a partial or corrupt record, `DiscardedBatch(segment, records)` when a batch never reached its commit
record, and `HintRebuilt(segment)` when a sealed segment had to be scanned because its hint was missing or did
not describe it.

## The sample app

`sample/` is `hoard-cli`, a small command line front end over a store directory. Build and run it with:

```
./gradlew :hoard-cli:installDist
sample/build/install/hoard/bin/hoard /tmp/store put planet saturn
sample/build/install/hoard/bin/hoard /tmp/store get planet
sample/build/install/hoard/bin/hoard /tmp/store keys planet
sample/build/install/hoard/bin/hoard /tmp/store stats
sample/build/install/hoard/bin/hoard /tmp/store compact
sample/build/install/hoard/bin/hoard /tmp/store repl
```

It stores and prints values as UTF-8 text, which is enough to exercise every public feature by hand.

`hoard-bench` is the benchmark behind the numbers below:

```
./gradlew :hoard-bench:run
```

## Roadmap

1. Per key TTL stored in the record, expired lazily on read and dropped at compaction.
2. A `hoard-serialization` module with typed `get` and `put` through kotlinx.serialization codecs.
3. An Android sample module with a Compose screen and a `DataStore` style Flow adapter.
4. An optional sorted index so prefix and range iteration become real scans instead of a filter.
5. Export and import of a whole store as one portable snapshot file.

## Design

A store directory holds numbered segments, a hint file per sealed segment, and a lock file:

```
000001.log   000001.hint
000002.log   000002.hint
000003.log                 <- the active segment, the one writes append to
hoard.lock
```

### Record layout

Every integer is big endian.

| Field | Bytes | Notes |
| --- | --- | --- |
| `crc32` | 4 | CRC32 over every byte that follows it |
| `timestamp` | 8 | Milliseconds, and what picks the winner during recovery |
| `flags` | 1 | Bit 0 tombstone, bit 1 batch member, bit 2 batch commit |
| `keyLen` | 2 | Unsigned, 1 to 65535 |
| `valueLen` | 4 | Zero or more |
| `key` | `keyLen` | UTF-8 |
| `value` | `valueLen` | Raw bytes |

A hint entry is `timestamp 8, keyLen 2, valueLen 4, offset 8, key`. There is no flags byte, so a `valueLen`
of -1 marks a tombstone. Hints have to carry tombstones, otherwise rebuilding a key directory from hints
alone would resurrect deleted keys.

### The key directory

Every live key maps to the segment, offset, key length, value length, and timestamp of its newest record.
A `ReentrantReadWriteLock` guards the map and nothing else: a reader takes the read lock, copies out the
location, releases it, and only then reads the file, so a slow disk never blocks the writer. Writes are
serialized by a separate lock that also covers rotation and the two short phases of compaction.

Timestamps are driven forward by hand rather than taken straight from the clock: each record gets
`max(now, previous + 1)`. Recovery orders records by timestamp, so two records for the same key must never
share one, and a system clock that steps backwards must not be able to resurrect an old value.

### Recovery

`open` takes an exclusive `FileChannel.tryLock` on `hoard.lock` and fails if another store holds it. Sealed
segments load from their hint file when it parses and every entry lands inside the segment, and are scanned
otherwise, with a fresh hint written afterwards. The highest numbered segment is always scanned, because it
is the one writes append to.

A scan verifies the checksum of every record and stops at the first one that is partial or damaged, then cuts
the file back to the last good offset. Everything before the damage is kept, everything after is gone.
Whichever record for a key has the newest timestamp wins, with ties going to the higher segment and offset.
Empty segments, which a crash or a compaction can leave behind, are deleted rather than scanned.

### Batches

A batch appends its members with the batch member flag set, then one commit record with the batch commit
flag, an empty key, and an empty value. The key directory is only updated after the commit record is on disk,
so nothing in a batch is readable early. A scan holds members back until it sees their commit record, and
members left dangling by a crash are both dropped and truncated away, so a later commit record cannot adopt
them.

### Compaction

Under the write lock, compaction takes the list of sealed segments and a snapshot of the key directory, then
releases the lock. It copies the live records into fresh segments numbered above the active one, verifying
each checksum on the way through and clearing the batch flags on the copy. Then it takes the lock again,
registers the new segments, and moves each key whose location has not changed since the snapshot. A key that
was rewritten while the copy was running keeps its newer record, and the copy that was made of it simply
becomes dead bytes. Finally the retired segments and their hints are deleted.

Compaction always processes every sealed segment at once. That is what makes it safe to drop tombstones:
any record a tombstone was hiding is in the same sweep. Compacted segments are always forced to disk before
the segments they replace are deleted, even under `SyncMode.Never`, because that is the one moment when the
only other copy of the data goes away.

### Limitations

- Every key lives in memory. Values do not, but the key directory is proportional to the number of keys.
- No range scans. `keys(prefix)` filters the whole key set, and the order is unspecified.
- One process and one `Hoard` per directory. The lock file makes a second open fail rather than corrupt.
- Watchers can drop changes. Emission uses `tryEmit` into a buffer of 256, so a collector that falls further
  behind than that misses what happened in between, and a collector only sees changes made after it started.
- Watchers do not complete when the store closes. Collect them in a scope you cancel.
- Hint files trade disk for startup time. With small values they can add a fifth to the size on disk.
- A sealed segment loaded from its hint is not checksum verified, because that is the point of the hint.
  Delete the hint to force a full scan.

### Benchmark

One run of `hoard-bench` on an Apple M4 Max, 36 GB of RAM, Apple SSD, macOS 15.7.3, OpenJDK 21.0.11 aarch64.
Keys are 16 bytes, values are 100 bytes, segments are sealed at 8 MB, and automatic compaction is off. This
is a plain single run harness rather than JMH, so read it as an order of magnitude, not a leaderboard entry.

| Phase | Operations | Throughput |
| --- | --- | --- |
| put | 200,000 | 522,915 ops/sec |
| get, random keys | 200,000 | 1,247,735 ops/sec |
| overwrite, random keys | 100,000 | 627,321 ops/sec |

Compaction of the 300,000 records written above took 0.36 seconds:

| | Before | After |
| --- | --- | --- |
| Directory on disk | 49,623,572 bytes | 33,704,082 bytes |
| Live bytes | 27,000,000 | 27,000,000 |
| Dead bytes | 13,500,000 | 826,470 |
| Segments | 5 | 4 |

The dead bytes that survive compaction are the ones inside the active segment, which is never rewritten.

### Credit

The design is Bitcask, described in "Bitcask: A Log-Structured Hash Table for Fast Key/Value Data" by Justin
Sheehy and David Smith at Basho. Hoard is a Kotlin reading of that paper, not a port of it.

## License

```
Copyright 2026 Vishist Varugeese

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
```
