package me.zdziszkee.database

import me.zdziszkee.database.api.Command
import me.zdziszkee.database.api.Database
import me.zdziszkee.database.api.Query
import me.zdziszkee.database.api.Rows
import me.zdziszkee.database.frontend.SqlException
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path

private val EXIT_COMMANDS = setOf("exit", "quit", "\\q")

fun main(args: Array<String>) {
    val dataFile = dataFile(args)
    val database = Database()
    dataFile?.let(database::loadFrom)
    val metrics = database.startMetrics()
    try {
        Repl(database, dataFile).run()
    } finally {
        // The metrics HTTP server keeps a non-daemon thread alive; close it so the JVM exits.
        metrics.close()
    }
}

private fun dataFile(args: Array<String>): Path? {
    val index = args.indexOf("--data")
    if (index < 0) return null
    val path = args.getOrNull(index + 1) ?: throw IllegalArgumentException("--data requires a file path")
    return Path.of(path)
}

private class Repl(
    private val database: Database,
    private val dataFile: Path?,
) {
    private val logger = LoggerFactory.getLogger(Repl::class.java)
    private val buffer = StringBuilder()

    fun run() {
        logger.info("Starting database REPL")
        while (true) {
            val line = readCommand() ?: break
            buffer.appendLine(line)
            if (line.trim().endsWith(";")) {
                try {
                    database.execute(buffer.toString()).forEach(::printResult)
                } catch (e: SqlException) {
                    logger.error("SQL error", e)
                    println("ERROR: ${e.message}")
                } finally {
                    // Earlier statements in the batch (including a COMMIT) already took effect.
                    persistCommittedState()
                    buffer.setLength(0)
                }
            }
        }
        logger.info("Database REPL stopped")
    }

    private fun persistCommittedState() {
        val file = dataFile ?: return
        if (database.inTransaction) return
        try {
            database.saveTo(file)
        } catch (e: IOException) {
            logger.error("Could not write the database file", e)
            println("ERROR: could not save the database: ${e.message}")
        }
    }

    private fun readCommand(): String? {
        print(if (buffer.isEmpty()) "db> " else " ...> ")
        System.out.flush()
        val line = readlnOrNull() ?: return null
        if (buffer.isEmpty() && line.trim().lowercase() in EXIT_COMMANDS) return null
        return line
    }

    private fun printResult(result: Query) {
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
