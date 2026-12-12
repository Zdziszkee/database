package me.zdziszkee.database

import ch.qos.logback.classic.LoggerContext
import me.zdziszkee.database.api.Command
import me.zdziszkee.database.api.Database
import me.zdziszkee.database.api.Query
import me.zdziszkee.database.api.Rows
import me.zdziszkee.database.frontend.Failure
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.Path as kotlinPath

private val EXIT_COMMANDS = setOf("exit", "quit", "\\q")

fun main(arguments: Array<String>) {
    val file = path(arguments)
    val database = Database()
    file?.let(database::loadFrom)
    val metrics = database.startMetrics()
    // Flush batched Loki logs on Ctrl-C/termination as well as on a clean exit:
    // without this, a short session loses every line still in the appender batch.
    Runtime.getRuntime().addShutdownHook(Thread { stopLogging() })
    try {
        Console(database, file).run()
    } finally {
        metrics.close()
        stopLogging()
    }
}

private fun stopLogging() {
    (LoggerFactory.getILoggerFactory() as? LoggerContext)?.stop()
}

private fun path(arguments: Array<String>): Path? {
    val index = arguments.indexOf("--data")
    if (index < 0) return null
    val path = arguments.getOrNull(index + 1) ?: throw IllegalArgumentException("--data requires a file path")
    return kotlinPath(path)
}

private class Console(
    private val database: Database,
    private val file: Path?,
) {
    private val logger = LoggerFactory.getLogger(Console::class.java)
    private val buffer = StringBuilder()

    fun run() {
        logger.info("Starting database REPL")
        while (true) {
            val line = read() ?: break
            buffer.appendLine(line)
            if (line.trim().endsWith(";")) {
                try {
                    database.execute(buffer.toString()).forEach(::show)
                } catch (exception: Failure) {
                    logger.error("SQL error", exception)
                    println("ERROR: ${exception.message}")
                } finally {
                    persist()
                    buffer.setLength(0)
                }
            }
        }
        logger.info("Database REPL stopped")
    }

    private fun persist() {
        if (database.inTransaction) return
        try {
            database.saveTo(file ?: return)
        } catch (exception: IOException) {
            logger.error("Could not write the database file", exception)
            println("ERROR: could not save the database: ${exception.message}")
        }
    }

    private fun read(): String? {
        print(if (buffer.isEmpty()) "db> " else " ...> ")
        System.out.flush()
        val line = readlnOrNull() ?: return null
        if (buffer.isEmpty() && line.trim().lowercase() in EXIT_COMMANDS) return null
        return line
    }

    private fun show(result: Query) {
        when (result) {
            is Command -> {
                println(result.message)
            }

            is Rows -> {
                println(result.columns.joinToString(" | "))
                result.forEach { row -> println(row.values.joinToString(" | ")) }
            }
        }
    }
}
