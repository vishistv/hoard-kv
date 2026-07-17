package dev.vishistv.hoard.cli

import dev.vishistv.hoard.Hoard
import dev.vishistv.hoard.HoardException
import dev.vishistv.hoard.getString
import dev.vishistv.hoard.putString
import java.io.File
import kotlin.system.exitProcess

private val COMMANDS = """
    put <key> <value>   store a value
    get <key>           print a value
    del <key>           remove a key
    keys [prefix]       list keys, optionally filtered
    stats               print store statistics
    compact             rewrite the sealed segments
    repl                start an interactive session
""".trimIndent()

private val USAGE = "usage: hoard <dir> <command> [args]\n\ncommands:\n$COMMANDS"

fun main(args: Array<String>) {
    if (args.size < 2) {
        System.err.println(USAGE)
        exitProcess(2)
    }
    val status = try {
        Hoard.open(File(args[0])).use { hoard ->
            if (args[1] == "repl") repl(hoard) else execute(hoard, args[1], args.drop(2))
        }
    } catch (e: HoardException) {
        System.err.println(e.message)
        1
    }
    exitProcess(status)
}

private fun execute(hoard: Hoard, command: String, args: List<String>): Int = when (command) {
    "put" -> if (args.size != 2) {
        usage("put <key> <value>")
    } else {
        hoard.putString(args[0], args[1])
        0
    }

    "get" -> if (args.size != 1) {
        usage("get <key>")
    } else {
        val value = hoard.getString(args[0])
        if (value == null) {
            System.err.println("${args[0]} is not in the store")
            1
        } else {
            println(value)
            0
        }
    }

    "del" -> if (args.size != 1) {
        usage("del <key>")
    } else if (hoard.delete(args[0])) {
        0
    } else {
        System.err.println("${args[0]} is not in the store")
        1
    }

    "keys" -> if (args.size > 1) {
        usage("keys [prefix]")
    } else {
        hoard.keys(args.firstOrNull() ?: "").sorted().forEach(::println)
        0
    }

    "stats" -> if (args.isNotEmpty()) {
        usage("stats")
    } else {
        val stats = hoard.stats()
        println("keys      ${stats.liveKeys}")
        println("segments  ${stats.segments}")
        println("live      ${stats.liveBytes} bytes")
        println("dead      ${stats.deadBytes} bytes")
        println("active    ${stats.activeSegmentBytes} bytes")
        0
    }

    "compact" -> if (args.isNotEmpty()) {
        usage("compact")
    } else {
        hoard.compact()
        0
    }

    else -> {
        System.err.println("unknown command: $command")
        System.err.println(COMMANDS)
        2
    }
}

private fun repl(hoard: Hoard): Int {
    println("hoard repl. 'help' lists the commands, 'exit' leaves.")
    while (true) {
        print("> ")
        System.out.flush()
        val line = readlnOrNull()?.trim() ?: break
        when {
            line.isEmpty() -> Unit
            line == "exit" || line == "quit" -> return 0
            line == "help" -> println(COMMANDS)
            else -> {
                val parts = line.split(Regex("\\s+"), limit = 3)
                try {
                    execute(hoard, parts[0], parts.drop(1))
                } catch (e: HoardException) {
                    System.err.println(e.message)
                }
            }
        }
    }
    return 0
}

private fun usage(form: String): Int {
    System.err.println("usage: hoard <dir> $form")
    return 2
}
