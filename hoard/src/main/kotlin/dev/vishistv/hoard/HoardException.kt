package dev.vishistv.hoard

/**
 * The single exception type Hoard raises.
 *
 * It covers rejected arguments, a directory already opened by another store, corrupt files, and IO failures.
 * The underlying [java.io.IOException] is always attached as the [cause] when there is one.
 */
public class HoardException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
